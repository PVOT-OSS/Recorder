/*
 * SPDX-FileCopyrightText: 2026 Saalim Quadri <danascape@gmail.com>
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.Toolbar
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import java.text.DateFormat
import java.text.DecimalFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.prauga.recorder.audio.AudioEditor
import org.prauga.recorder.audio.WaveformExtractor
import org.prauga.recorder.clip.ClipDialog
import org.prauga.recorder.clip.ClipExporter
import org.prauga.recorder.common.MS_PER_SECOND
import org.prauga.recorder.common.formatDuration
import org.prauga.recorder.models.Recording
import org.prauga.recorder.playback.PlaybackService
import org.prauga.recorder.repository.RecordingsRepository
import org.prauga.recorder.transcription.Keywords
import org.prauga.recorder.transcription.TranscriptExport
import org.prauga.recorder.ui.LabelsDialog
import org.prauga.recorder.ui.PlaybackWaveformView
import org.prauga.recorder.ui.RenameDialog
import org.prauga.recorder.ui.TranscriptPane
import org.prauga.recorder.utils.PreferencesManager
import org.prauga.recorder.utils.RecordIntentHelper
import org.prauga.recorder.viewmodels.RecordingsViewModel

@Suppress("TooManyFunctions") // One screen: lifecycle callbacks plus one function per menu action
class PlayerActivity : AppCompatActivity(R.layout.activity_player) {
    private val toolbar by lazy { findViewById<Toolbar>(R.id.toolbar) }
    private val subtitleTextView by lazy { findViewById<TextView>(R.id.subtitleTextView) }
    val waveformView by lazy { findViewById<PlaybackWaveformView>(R.id.waveformView) }
    private val positionTextView by lazy { findViewById<TextView>(R.id.positionTextView) }
    private val durationTextView by lazy { findViewById<TextView>(R.id.durationTextView) }
    private val playPauseButton by lazy { findViewById<FloatingActionButton>(R.id.playPauseButton) }
    private val speedButton by lazy { findViewById<Button>(R.id.speedButton) }
    private val skipSilenceButton by lazy { findViewById<Button>(R.id.skipSilenceButton) }

    private val preferences by lazy { PreferencesManager(this) }
    private val model by lazy { RecordingsViewModel(application) }

    private var controllerFuture: ListenableFuture<MediaController>? = null
    var controller: MediaController? = null
        private set

    var recording: Recording? = null
        private set

    private val handler = Handler(Looper.getMainLooper())
    private val ticker =
        object : Runnable {
            override fun run() {
                updatePosition()
                // Only poll while playing; seeks and state changes update the position themselves
                if (controller?.isPlaying == true) handler.postDelayed(this, TICK_MS)
            }
        }

    private val playerListener =
        object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                updatePlayPause()
                handler.removeCallbacks(ticker)
                handler.post(ticker)
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                updatePosition()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                updatePlayPause()
                updatePosition()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = ""

        val content = findViewById<View>(R.id.playerContent)
        ViewCompat.setOnApplyWindowInsetsListener(content) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.updatePadding(left = bars.left, right = bars.right, bottom = bars.bottom)
            insets
        }

        playPauseButton.setOnClickListener {
            controller?.let { if (it.isPlaying) it.pause() else it.play() }
        }
        findViewById<ImageButton>(R.id.rewindButton).setOnClickListener { controller?.seekBack() }
        findViewById<ImageButton>(R.id.forwardButton).setOnClickListener {
            controller?.seekForward()
        }
        speedButton.setOnClickListener { showSpeedMenu() }
        skipSilenceButton.setOnClickListener {
            preferences.skipSilence = skipSilenceButton.isSelected.not()
            applySkipSilence()
        }
        waveformView.listener =
            object : PlaybackWaveformView.Listener {
                override fun onScrub(positionMs: Long) {
                    positionTextView.text = formatDuration(positionMs)
                }

                override fun onSeek(positionMs: Long) {
                    controller?.seekTo(positionMs)
                }

                override fun onSelectionChanged(startMs: Long, endMs: Long) {
                    updateSelectionText()
                }
            }

        findViewById<Button>(R.id.trimButton).setOnClickListener { cut(AudioEditor.Mode.KEEP) }
        findViewById<Button>(R.id.removeButton).setOnClickListener { cut(AudioEditor.Mode.REMOVE) }

        val uri = intent.data ?: intent.getStringExtra(EXTRA_URI)?.let(Uri::parse)
        if (uri == null) {
            finish()
            return
        }
        lifecycleScope.launch {
            val recording = RecordingsRepository.recording(this@PlayerActivity, uri)
            if (recording == null) {
                Toast.makeText(this@PlayerActivity, R.string.player_not_found, Toast.LENGTH_SHORT)
                    .show()
                finish()
                return@launch
            }
            bind(recording)
            waveformView.setWaveform(
                WaveformExtractor.load(this@PlayerActivity, recording.id, recording.uri),
                recording.duration,
            )
            connect(recording)
            transcriptPane.bind(recording)
        }
    }

    val transcriptPane by lazy { TranscriptPane(this, findViewById(R.id.detailContainer)) }

    private fun bind(recording: Recording) {
        this.recording = recording
        // The full title lives in the content; the toolbar is too narrow next to its actions
        title = recording.title.substringBeforeLast('.')
        supportActionBar?.title = null
        findViewById<TextView>(R.id.playerTitleTextView).text = title
        val date =
            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                .format(recording.dateAdded)
        subtitleTextView.text = listOfNotNull(date, recording.locationName).joinToString(" · ")
        durationTextView.text = formatDuration(recording.duration)
        invalidateOptionsMenu()
    }

    private fun connect(recording: Recording) {
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener(
            {
                val controller = future.get()
                this.controller = controller
                controller.addListener(playerListener)
                if (controller.currentMediaItem?.mediaId != recording.uri.toString()) {
                    controller.setMediaItem(
                        MediaItem.Builder()
                            .setMediaId(recording.uri.toString())
                            .setUri(recording.uri)
                            .setMediaMetadata(
                                MediaMetadata.Builder()
                                    .setTitle(recording.title.substringBeforeLast('.'))
                                    .setArtist(getString(R.string.app_name))
                                    .build()
                            )
                            .build()
                    )
                    controller.prepare()
                    controller.play()
                }
                controller.setPlaybackSpeed(preferences.playbackSpeed)
                applySkipSilence()
                updatePlayPause()
                handler.post(ticker)
            },
            MoreExecutors.directExecutor(),
        )
    }

    private fun applySkipSilence() {
        val enabled = preferences.skipSilence
        skipSilenceButton.isSelected = enabled
        (skipSilenceButton as? MaterialButton)?.isChecked = enabled
        controller?.sendCustomCommand(
            SessionCommand(PlaybackService.COMMAND_SKIP_SILENCE, Bundle.EMPTY),
            bundleOf(PlaybackService.EXTRA_ENABLED to enabled),
        )
    }

    private fun showSpeedMenu() {
        val popup = PopupMenu(this, speedButton)
        SPEEDS.forEachIndexed { i, speed ->
            popup.menu.add(
                0,
                i,
                i,
                getString(R.string.player_speed_value, speedFormat.format(speed)),
            )
        }
        popup.setOnMenuItemClickListener {
            val speed = SPEEDS[it.itemId]
            preferences.playbackSpeed = speed
            controller?.setPlaybackSpeed(speed)
            updateSpeed()
            true
        }
        popup.show()
    }

    private fun updateSpeed() {
        speedButton.text =
            getString(R.string.player_speed_value, speedFormat.format(preferences.playbackSpeed))
    }

    private fun updatePlayPause() {
        val playing = controller?.isPlaying == true
        playPauseButton.setImageResource(
            if (playing) R.drawable.ic_pause else R.drawable.ic_play_arrow
        )
        playPauseButton.contentDescription =
            getString(if (playing) R.string.pause else R.string.play)
    }

    private fun updatePosition() {
        val controller = controller ?: return
        val position = controller.currentPosition
        waveformView.positionMs = position
        positionTextView.text = formatDuration(position)
        transcriptPane.onPosition(position)
    }

    fun seekTo(positionMs: Long) {
        controller?.seekTo(positionMs)
        updatePosition()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.data != this.intent.data) {
            controller?.clearMediaItems()
            setIntent(intent)
            recreate()
        }
    }

    override fun onStart() {
        super.onStart()
        updateSpeed()
        if (controller != null) {
            handler.removeCallbacks(ticker)
            handler.post(ticker)
        }
    }

    override fun onStop() {
        handler.removeCallbacks(ticker)
        super.onStop()
    }

    override fun onDestroy() {
        controller?.removeListener(playerListener)
        controllerFuture?.let { MediaController.releaseFuture(it) }
        super.onDestroy()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_player, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val favourite = recording?.favourite == true
        val hasTranscript = transcriptPane.hasTranscript
        menu.findItem(R.id.action_search_transcript)?.isVisible = hasTranscript
        menu.findItem(R.id.action_export_transcript)?.isVisible = hasTranscript
        menu.findItem(R.id.action_summary)?.isVisible = hasTranscript
        menu.findItem(R.id.action_transcribe)?.isVisible = recording != null
        menu.findItem(R.id.action_favourite)?.apply {
            setIcon(if (favourite) R.drawable.ic_star else R.drawable.ic_star_border)
            setTitle(if (favourite) R.string.unfavourite else R.string.favourite)
        }
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        val recording = recording
        return when {
            recording == null -> super.onOptionsItemSelected(item)
            onTranscriptItem(item, recording) || onRecordingItem(item, recording) -> true
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun onTranscriptItem(item: MenuItem, recording: Recording): Boolean {
        when (item.itemId) {
            R.id.action_transcribe -> transcriptPane.transcribe()
            R.id.action_search_transcript -> transcriptPane.showSearch(true)
            R.id.action_export_transcript -> exportTranscript(recording)
            R.id.action_summary -> showSummary()
            else -> return false
        }
        return true
    }

    private fun onRecordingItem(item: MenuItem, recording: Recording): Boolean {
        when (item.itemId) {
            android.R.id.home -> finish()
            R.id.action_favourite -> toggleFavourite(recording)
            R.id.action_labels -> editLabels(recording)
            R.id.action_clip -> ClipDialog(this).show(recording, clipRange(recording))
            R.id.action_edit -> setEditMode(!waveformView.selectionEnabled)
            R.id.action_share ->
                startActivity(RecordIntentHelper.getShareIntent(recording.uri, recording.mimeType))
            R.id.action_rename -> rename(recording)
            R.id.action_delete -> confirmDelete(recording)
            else -> return false
        }
        return true
    }

    private fun toggleFavourite(recording: Recording) {
        lifecycleScope.launch {
            val favourite = !recording.favourite
            RecordingsRepository.setFavourite(this@PlayerActivity, recording.id, favourite)
            bind(recording.copy(favourite = favourite))
        }
    }

    private fun editLabels(recording: Recording) {
        lifecycleScope.launch {
            val known =
                withContext(Dispatchers.IO) {
                    RecordingsRepository.knownLabels(this@PlayerActivity)
                }
            LabelsDialog.show(this@PlayerActivity, recording.labels, known) { labels ->
                lifecycleScope.launch {
                    RecordingsRepository.setLabels(this@PlayerActivity, recording, labels)
                    bind(recording.copy(labels = labels))
                }
            }
        }
    }

    private fun rename(recording: Recording) {
        RenameDialog.show(
            this,
            recording.title.substringBeforeLast('.'),
            Keywords.suggestTitles(transcriptPane.transcript, recording.locationName),
        ) { name ->
            lifecycleScope.launch {
                val newName = name + "." + recording.title.substringAfterLast('.', "m4a")
                model.renameRecording(recording, newName)
                bind(recording.copy(title = newName))
            }
        }
    }

    private fun confirmDelete(recording: Recording) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete_title)
            .setMessage(R.string.trash_move_message)
            .setPositiveButton(R.string.delete) { _, _ ->
                lifecycleScope.launch {
                    controller?.stop()
                    controller?.clearMediaItems()
                    model.deleteRecordings(recording)
                    finish()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** The selection in edit mode, otherwise up to a clip's length from the playhead. */
    private fun clipRange(recording: Recording): LongRange =
        if (waveformView.selectionEnabled) {
            waveformView.selectionStartMs..waveformView.selectionEndMs
        } else {
            val latest = (recording.duration - MS_PER_SECOND).coerceAtLeast(0)
            val from = (controller?.currentPosition ?: 0L).coerceAtMost(latest)
            from..minOf(recording.duration, from + ClipExporter.MAX_LENGTH_MS)
        }

    private fun showSummary() {
        val moments = Keywords.summary(transcriptPane.transcript)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.transcript_summary)
            .setItems(
                moments
                    .map { s ->
                        listOfNotNull(
                                formatDuration(s.startMs),
                                transcriptPane.speakerName(s.speaker),
                            )
                            .joinToString(" · ") + "\n" + s.text
                    }
                    .toTypedArray()
            ) { _, which ->
                seekTo(moments[which].startMs)
            }
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun exportTranscript(recording: Recording) {
        val formats = TranscriptExport.Format.entries
        val labels =
            arrayOf(
                getString(R.string.transcript_export_text),
                getString(R.string.transcript_export_srt),
                getString(R.string.transcript_export_vtt),
            )
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.transcript_export)
            .setItems(labels) { _, which ->
                startActivity(
                    TranscriptExport.shareIntent(
                        this,
                        recording.title.substringBeforeLast('.'),
                        transcriptPane.transcript,
                        formats[which],
                        transcriptPane::speakerName,
                    )
                )
            }
            .show()
    }

    private fun setEditMode(enabled: Boolean) {
        waveformView.selectionEnabled = enabled
        findViewById<View>(R.id.editBar).visibility = if (enabled) View.VISIBLE else View.GONE
        if (enabled) updateSelectionText()
    }

    private fun updateSelectionText() {
        findViewById<TextView>(R.id.selectionTextView).text =
            getString(
                R.string.edit_selection,
                formatDuration(waveformView.selectionStartMs),
                formatDuration(waveformView.selectionEndMs),
            )
    }

    private fun cut(mode: AudioEditor.Mode) {
        val recording = recording ?: return
        val base = recording.title.substringBeforeLast('.')
        RenameDialog.show(this, getString(R.string.edit_copy_name, base)) { name ->
            val progress =
                MaterialAlertDialogBuilder(this)
                    .setMessage(R.string.edit_saving)
                    .setCancelable(false)
                    .show()
            lifecycleScope.launch {
                val uri = saveCut(recording, mode, name)
                progress.dismiss()
                if (uri == null) {
                    Toast.makeText(this@PlayerActivity, R.string.edit_failed, Toast.LENGTH_SHORT)
                        .show()
                } else {
                    onNewIntent(intent(this@PlayerActivity, Uri.parse(uri)))
                }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught") // Codecs and muxers fail in vendor-specific ways
    private suspend fun saveCut(
        recording: Recording,
        mode: AudioEditor.Mode,
        name: String,
    ): String? =
        try {
            AudioEditor.cut(
                this,
                recording,
                waveformView.selectionStartMs,
                waveformView.selectionEndMs,
                mode,
                name,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Edit failed", e)
            null
        }

    companion object {
        private const val TAG = "PlayerActivity"
        private const val TICK_MS = 50L
        private const val EXTRA_URI = "uri"
        private val SPEEDS = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f, 3f)
        private val speedFormat = DecimalFormat("0.##")

        fun intent(context: Context, uri: Uri) =
            Intent(context, PlayerActivity::class.java).setData(uri)
    }
}
