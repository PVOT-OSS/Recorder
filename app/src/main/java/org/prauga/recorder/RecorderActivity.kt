/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder

import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.TypedValue
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.R as AppCompatR
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SearchView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.Observer
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.selection.SelectionPredicates
import androidx.recyclerview.selection.SelectionTracker
import androidx.recyclerview.selection.StorageStrategy
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.R as MaterialR
import com.google.android.material.appbar.CollapsingToolbarLayout
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.progressindicator.CircularProgressIndicator
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.prauga.recorder.list.RecordingItemCallbacks
import org.prauga.recorder.list.RecordingItemDetailsLookup
import org.prauga.recorder.list.RecordingsAdapter
import org.prauga.recorder.models.Recording
import org.prauga.recorder.models.UiStatus
import org.prauga.recorder.repository.RecordingsRepository
import org.prauga.recorder.service.RecorderConnection
import org.prauga.recorder.ui.EmptyState
import org.prauga.recorder.ui.LabelsDialog
import org.prauga.recorder.ui.RecordingSheet
import org.prauga.recorder.ui.RenameDialog
import org.prauga.recorder.utils.LocationHelper
import org.prauga.recorder.utils.PermissionManager
import org.prauga.recorder.utils.PreferencesManager
import org.prauga.recorder.utils.RecordIntentHelper
import org.prauga.recorder.utils.Utils
import org.prauga.recorder.viewmodels.RecordingsViewModel

@Suppress("TooManyFunctions") // One screen: lifecycle callbacks plus one function per action
class RecorderActivity : AppCompatActivity() {
    // View models
    private val model: RecordingsViewModel by viewModels()

    // Recording
    private val floatingActionButton by lazy {
        findViewById<FloatingActionButton>(R.id.floatingActionButton)
    }
    private val recordingSheet: RecordingSheet by lazy {
        RecordingSheet(
            findViewById(android.R.id.content),
            onStop = { toggleSoundRecorder() },
            onTogglePause = { connection.togglePause() },
            onVisibilityChanged = { shown ->
                if (shown) floatingActionButton.hide() else floatingActionButton.show()
            },
        )
    }
    private val connection =
        RecorderConnection(
            this,
            object : RecorderConnection.Listener {
                override fun onStatus(status: UiStatus) = setStatus(status)

                override fun onAmplitude(amplitude: Int) {
                    recordingSheet.setAmplitude(amplitude)
                }

                override fun onElapsedTime(seconds: Long) {
                    recordingSheet.setElapsedTime(seconds)
                }

                override fun onTranscript(text: String) {
                    recordingSheet.setTranscript(text)
                }
            },
        )
    private val locationHelper by lazy { LocationHelper(this) }
    private val permissionManager by lazy { PermissionManager(this) }
    private val preferencesManager by lazy { PreferencesManager(this) }
    private var uiStatus = UiStatus.READY
    private var returnAudio = false
    private var hasRecordedAudio = false
    private var pendingAction: String? = null
    private var startJob: Job? = null
    private var scrollToTop = false

    // Views
    private val contentView by lazy { findViewById<View>(android.R.id.content) }
    private val emptyState by lazy { EmptyState(this) }
    private val listLoadingProgressBar by lazy {
        findViewById<CircularProgressIndicator>(R.id.listLoadingProgressBar)
    }
    private val listRecyclerView by lazy { findViewById<RecyclerView>(R.id.listRecyclerView) }
    private val collapsingToolbar by lazy {
        findViewById<CollapsingToolbarLayout>(R.id.collapsingToolbar)
    }
    private val toolbar by lazy { findViewById<MaterialToolbar>(R.id.toolbar) }

    // Adapters
    private val recordingItemCallbacks =
        object : RecordingItemCallbacks {
            override fun onPlay(recording: Recording) {
                this@RecorderActivity.onPlay(recording)
            }

            override fun onShare(recording: Recording) {
                this@RecorderActivity.onShare(recording)
            }

            override fun onDelete(recording: Recording) {
                this@RecorderActivity.onDelete(recording)
            }

            override fun onRename(recording: Recording) {
                this@RecorderActivity.onRename(recording)
            }

            override fun onEditLabels(recording: Recording) {
                LabelsDialog.show(this@RecorderActivity, recording.labels, model.labels.value) {
                    lifecycleScope.launch {
                        RecordingsRepository.setLabels(this@RecorderActivity, recording, it)
                    }
                }
            }

            override fun onToggleFavourite(recording: Recording) {
                lifecycleScope.launch {
                    RecordingsRepository.setFavourite(
                        this@RecorderActivity,
                        recording.id,
                        !recording.favourite,
                    )
                }
            }
        }
    private val recordingsAdapter by lazy { RecordingsAdapter(model, recordingItemCallbacks) }

    // Selection
    private var selectionTracker: SelectionTracker<Recording>? = null

    private val selectionTrackerObserver =
        object : SelectionTracker.SelectionObserver<Recording>() {
            override fun onSelectionChanged() {
                super.onSelectionChanged()

                updateSelection()
            }

            override fun onSelectionRefresh() {
                super.onSelectionRefresh()

                updateSelection()
            }

            override fun onSelectionRestored() {
                super.onSelectionRestored()

                updateSelection()
            }
        }

    private var actionMode: ActionMode? = null

    private val actionModeCallback =
        object : ActionMode.Callback {
            override fun onCreateActionMode(mode: ActionMode?, menu: Menu?): Boolean {
                menuInflater.inflate(R.menu.menu_list_action_mode, menu)
                return true
            }

            override fun onPrepareActionMode(mode: ActionMode?, menu: Menu?) = false

            override fun onActionItemClicked(mode: ActionMode?, item: MenuItem?) =
                selectionTracker
                    ?.selection
                    ?.toList()
                    ?.toTypedArray()
                    ?.takeUnless { it.isEmpty() }
                    ?.let { selection ->
                        when (item?.itemId) {
                            R.id.deleteForever -> {
                                MaterialAlertDialogBuilder(this@RecorderActivity)
                                    .setTitle(R.string.delete_selected_title)
                                    .setMessage(getString(R.string.trash_move_selected_message))
                                    .setPositiveButton(R.string.delete) {
                                        _: DialogInterface?,
                                        _: Int ->
                                        selectionTracker?.clearSelection()
                                        lifecycleScope.launch { model.deleteRecordings(*selection) }
                                    }
                                    .setNegativeButton(R.string.cancel, null)
                                    .show()

                                true
                            }

                            R.id.share -> {
                                val uris = selection.map { it.uri }

                                startActivity(RecordIntentHelper.getShareIntents(uris, TYPE_AUDIO))

                                true
                            }

                            else -> false
                        }
                    } ?: false

            override fun onDestroyActionMode(mode: ActionMode?) {
                selectionTracker?.clearSelection()
            }
        }

    private val inSelectionModeObserver = Observer { inSelectionMode: Boolean ->
        if (inSelectionMode) {
            startSelectionMode()
        } else {
            endSelectionMode()
        }
    }

    private val importLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isEmpty()) return@registerForActivityResult
            lifecycleScope.launch {
                val count = uris.count {
                    RecordingsRepository.import(this@RecorderActivity, it) != null
                }
                Toast.makeText(
                        this@RecorderActivity,
                        resources.getQuantityString(R.plurals.import_done, count, count),
                        Toast.LENGTH_SHORT,
                    )
                    .show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContentView(R.layout.activity_main)

        // Setup edge-to-edge
        WindowCompat.setDecorFitsSystemWindows(window, false)

        setSupportActionBar(toolbar)

        floatingActionButton.setOnClickListener { toggleSoundRecorder() }
        applyInsets()

        returnAudio = MediaStore.Audio.Media.RECORD_SOUND_ACTION == intent.action
        // Actions are one-shot: never replay them when restored or reopened from recents
        val fromHistory = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        pendingAction = if (savedInstanceState == null && !fromHistory) intent.action else null
        if (savedInstanceState == null && !preferencesManager.onboarded && !returnAudio) {
            startActivity(Intent(this, OnboardingActivity::class.java))
        }
        lifecycle.addObserver(connection)

        listRecyclerView.layoutManager = LinearLayoutManager(this)
        listRecyclerView.adapter = recordingsAdapter

        selectionTracker =
            SelectionTracker.Builder(
                    "recordings",
                    listRecyclerView,
                    recordingsAdapter.itemKeyProvider,
                    RecordingItemDetailsLookup(listRecyclerView),
                    StorageStrategy.createParcelableStorage(Recording::class.java),
                )
                .withSelectionPredicate(SelectionPredicates.createSelectAnything())
                .build()
                .also {
                    recordingsAdapter.selectionTracker = it
                    it.addObserver(selectionTrackerObserver)
                }

        model.inSelectionMode.observe(this, inSelectionModeObserver)

        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { model.labels.collectLatest { updateFilterChips(it) } }
                model.recordings.collectLatest { showRecordings(it) }
            }
        }
    }

    private fun applyInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(floatingActionButton) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            (v.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin =
                bars.bottom + resources.getDimensionPixelSize(R.dimen.fab_margin)
            insets
        }
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.recordingSheet)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.updatePadding(
                bottom = bars.bottom + resources.getDimensionPixelSize(R.dimen.fab_margin)
            )
            insets
        }
        ViewCompat.setOnApplyWindowInsetsListener(contentView) { _, windowInsets ->
            val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())

            listRecyclerView.updatePadding(
                bottom =
                    insets.bottom + resources.getDimensionPixelSize(R.dimen.list_fab_clearance),
                left = insets.left,
                right = insets.right,
            )

            windowInsets
        }
    }

    private fun showRecordings(listing: RecordingsViewModel.Listing?) {
        if (listing == null) {
            listLoadingProgressBar.show()
            return
        }
        listLoadingProgressBar.hide()
        recordingsAdapter.submitList(listing.recordings) {
            if (scrollToTop && !listing.isFiltered) {
                scrollToTop = false
                listRecyclerView.scrollToPosition(0)
            }
        }
        when {
            listing.recordings.isNotEmpty() -> emptyState.hide()
            listing.isFiltered ->
                emptyState.show(
                    R.drawable.ic_search,
                    R.string.list_no_results,
                    R.string.list_no_results_message,
                )
            else ->
                emptyState.show(
                    R.drawable.ic_mic,
                    R.string.list_empty_title,
                    R.string.list_error_empty,
                )
        }
        dropMissingFromSelection(listing.recordings)
    }

    /** Recordings can disappear while selected: filtered out, or deleted by another app. */
    private fun dropMissingFromSelection(shown: List<Recording>) {
        val tracker = selectionTracker ?: return
        val missing = tracker.selection.toList() - shown.toSet()
        if (missing.isNotEmpty()) tracker.setItemsSelected(missing, false)
    }

    private fun updateFilterChips(labels: List<String>) {
        val group = findViewById<ChipGroup>(R.id.filterChipGroup)
        group.setOnCheckedStateChangeListener(null)
        group.removeAllViews()
        val filters =
            listOf(RecordingsViewModel.Filter.All, RecordingsViewModel.Filter.Favourites) +
                labels.map { RecordingsViewModel.Filter.Label(it) }
        if (model.filter.value !in filters) model.filter.value = RecordingsViewModel.Filter.All
        for (filter in filters) {
            val chip =
                Chip(this).apply {
                    id = View.generateViewId()
                    isCheckable = true
                    text =
                        when (filter) {
                            RecordingsViewModel.Filter.All -> getString(R.string.filter_all)
                            RecordingsViewModel.Filter.Favourites ->
                                getString(R.string.filter_favourites)
                            is RecordingsViewModel.Filter.Label -> filter.name
                        }
                    tag = filter
                }
            group.addView(chip)
            if (filter == model.filter.value) group.check(chip.id)
        }
        group.setOnCheckedStateChangeListener { g, ids ->
            ids.firstOrNull()?.let {
                model.filter.value = g.findViewById<Chip>(it).tag as RecordingsViewModel.Filter
            }
        }
    }

    fun onPlay(recording: Recording) {
        startActivity(PlayerActivity.intent(this, recording.uri))
    }

    fun onShare(recording: Recording) {
        startActivity(RecordIntentHelper.getShareIntent(recording.uri, TYPE_AUDIO))
    }

    fun onDelete(recording: Recording) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete_title)
            .setMessage(R.string.trash_move_message)
            .setPositiveButton(R.string.delete) { _: DialogInterface?, _: Int ->
                lifecycleScope.launch { model.deleteRecordings(recording) }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    fun onRename(recording: Recording) {
        RenameDialog.show(this, recording.title) { name ->
            lifecycleScope.launch { model.renameRecording(recording, name) }
        }
    }

    private val searchExpandListener =
        object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(item: MenuItem): Boolean {
                setTitleFolds(false)
                return true
            }

            override fun onMenuItemActionCollapse(item: MenuItem): Boolean {
                setTitleFolds(true)
                scrollToTop = true
                return true
            }
        }

    /** The large title makes no sense above a search field, so it goes away while searching. */
    private fun setTitleFolds(folds: Boolean) {
        val attribute =
            if (folds) MaterialR.attr.collapsingToolbarLayoutMediumSize
            else AppCompatR.attr.actionBarSize
        val size = TypedValue()
        theme.resolveAttribute(attribute, size, true)
        collapsingToolbar.isTitleEnabled = folds
        collapsingToolbar.updateLayoutParams {
            height = TypedValue.complexToDimensionPixelSize(size.data, resources.displayMetrics)
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        super.onCreateOptionsMenu(menu)
        val inflater = menuInflater
        inflater.inflate(R.menu.menu_list, menu)
        val searchItem = menu.findItem(R.id.action_search)
        searchItem.setOnActionExpandListener(searchExpandListener)
        val restoredQuery = model.query.value
        (searchItem.actionView as? SearchView)?.apply {
            queryHint = getString(R.string.search_hint)
            maxWidth = Int.MAX_VALUE
            if (restoredQuery.isNotEmpty()) {
                // Expanding while the menu is still being built loses the item's icon
                toolbar.post {
                    searchItem.expandActionView()
                    setQuery(restoredQuery, false)
                }
            }
            setOnQueryTextListener(
                object : SearchView.OnQueryTextListener {
                    override fun onQueryTextSubmit(query: String) = true

                    override fun onQueryTextChange(newText: String): Boolean {
                        model.query.value = newText
                        return true
                    }
                }
            )
        }
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val deleteAllItem = menu.findItem(R.id.action_delete_all)
        val hasItems = recordingsAdapter.itemCount > 0
        deleteAllItem.setEnabled(hasItems)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem) =
        when (item.itemId) {
            R.id.action_settings -> {
                startActivity(
                    Intent(this, SettingsActivity::class.java)
                        .putExtra(SettingsActivity.EXTRA_IS_RECORDING, uiStatus != UiStatus.READY)
                )
                true
            }

            R.id.action_import -> {
                importLauncher.launch(arrayOf("audio/*"))
                true
            }

            R.id.action_trash -> {
                startActivity(Intent(this, TrashActivity::class.java))
                true
            }

            R.id.action_delete_all -> {
                promptDeleteAllRecordings()
                true
            }

            else -> false
        }

    private fun updateSelection() {
        model.inSelectionMode.value = selectionTracker?.hasSelection() == true

        selectionTracker
            ?.selection
            ?.count()
            ?.takeIf { it > 0 }
            ?.let {
                startSelectionMode().apply {
                    title = resources.getQuantityString(R.plurals.recording_selection_count, it, it)
                }
            }
    }

    private fun startSelectionMode() =
        actionMode ?: toolbar.startActionMode(actionModeCallback).also { actionMode = it }

    private fun endSelectionMode() {
        actionMode?.finish()
        actionMode = null
    }

    override fun onActionModeFinished(mode: ActionMode) {
        super.onActionModeFinished(mode)
        endSelectionMode()
    }

    private fun promptDeleteAllRecordings() {
        if (recordingsAdapter.itemCount == 0) {
            return
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete_all_title)
            .setMessage(getString(R.string.trash_move_all_message))
            .setPositiveButton(R.string.delete) { _: DialogInterface?, _: Int ->
                lifecycleScope.launch {
                    model.deleteRecordings(*recordingsAdapter.currentList.toTypedArray())
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)

        if (requestCode == PermissionManager.REQUEST_CODE) {
            if (permissionManager.hasRecordAudioPermission()) {
                toggleAfterPermissionRequest()
            } else {
                permissionManager.onEssentialPermissionsDenied()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        pendingAction = intent.action
        if (connection.isConnected) applyPendingAction()
    }

    /** START/STOP from the tile, widget, shortcut or automation apps, applied once connected. */
    private fun applyPendingAction() {
        val action = pendingAction ?: return
        pendingAction = null
        if (!returnAudio) setIntent(Intent(intent).setAction(Intent.ACTION_MAIN))
        when {
            action == ACTION_START_RECORDING && uiStatus == UiStatus.READY -> toggleSoundRecorder()
            action == ACTION_STOP_RECORDING && uiStatus != UiStatus.READY -> toggleSoundRecorder()
            action == ACTION_TOGGLE_RECORDING -> toggleSoundRecorder()
        }
    }

    private fun setStatus(status: UiStatus) {
        uiStatus = status
        recordingSheet.setStatus(status)
        applyPendingAction()

        if (returnAudio && hasRecordedAudio && status == UiStatus.READY) {
            Utils.cancelShareNotification(this)
            promptUser()
        }
    }

    private fun toggleAfterPermissionRequest() {
        Handler(Looper.getMainLooper()).postDelayed({ toggleSoundRecorder() }, PERMISSION_SETTLE_MS)
    }

    private fun toggleSoundRecorder() {
        if (permissionManager.requestEssentialPermissions()) {
            return
        }

        when (uiStatus) {
            UiStatus.READY -> startRecording()
            UiStatus.RECORDING,
            UiStatus.PAUSED -> {
                connection.stop()
                hasRecordedAudio = true
            }
            UiStatus.SAVING -> Unit
        }
    }

    private fun startRecording() {
        if (startJob?.isActive == true) return
        startJob = lifecycleScope.launch { connection.start(newRecordFileName(placeName())) }
    }

    /** The place for the file name; the geocoder may need the network, so don't wait for long. */
    private suspend fun placeName(): String? {
        if (!preferencesManager.tagWithLocation) return null
        val name = RecorderApplication.appScope.async { locationHelper.currentLocationName }
        return withTimeoutOrNull(PLACE_NAME_TIMEOUT_MS) { name.await() }
    }

    private fun confirmLastResult() {
        val resultIntent =
            Intent()
                .setData(preferencesManager.lastItemUri)
                .setFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        setResult(RESULT_OK, resultIntent)
        finish()
    }

    private fun discardLastResult() {
        preferencesManager.lastItemUri?.let {
            lifecycleScope.launch {
                model.deleteRecordings(it)
                preferencesManager.lastItemUri = null
            }
        }
        cancelResult(true)
    }

    private fun cancelResult(quit: Boolean) {
        setResult(RESULT_CANCELED, Intent())
        hasRecordedAudio = false
        if (quit) {
            finish()
        }
    }

    private fun promptUser() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.confirm_result_title)
            .setMessage(R.string.confirm_result_message)
            .setPositiveButton(R.string.confirm) { _: DialogInterface?, _: Int ->
                confirmLastResult()
            }
            .setNegativeButton(R.string.discard) { _: DialogInterface?, _: Int ->
                discardLastResult()
            }
            .setNeutralButton(R.string.record_again) { _: DialogInterface?, _: Int ->
                cancelResult(false)
            }
            .setCancelable(false)
            .show()
    }

    private fun newRecordFileName(placeName: String?): String {
        val formatter =
            DateTimeFormatterBuilder()
                .append(DateTimeFormatter.ISO_LOCAL_DATE)
                .appendLiteral(' ')
                .append(DateTimeFormatter.ISO_LOCAL_TIME)
                .toFormatter(Locale.getDefault())
        val now = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS)
        // The service formats the extension in, and the name becomes a file name
        val tag = (placeName ?: FILE_NAME_FALLBACK).replace(Regex("[%/]"), " ")
        return String.format(FILE_NAME_BASE, tag, formatter.format(now)) + ".%1\$s"
    }

    companion object {
        private const val PLACE_NAME_TIMEOUT_MS = 1000L
        private const val PERMISSION_SETTLE_MS = 500L
        private const val TYPE_AUDIO = "audio/*"

        const val ACTION_START_RECORDING = "org.prauga.recorder.action.START_RECORDING"
        const val ACTION_STOP_RECORDING = "org.prauga.recorder.action.STOP_RECORDING"
        const val ACTION_TOGGLE_RECORDING = "org.prauga.recorder.action.TOGGLE_RECORDING"

        private const val FILE_NAME_BASE = "%1\$s (%2\$s)"
        private const val FILE_NAME_FALLBACK = "Sound record"
    }
}
