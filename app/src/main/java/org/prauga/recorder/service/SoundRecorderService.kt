/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.service

import android.Manifest.permission
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.util.Log
import androidx.annotation.RequiresPermission
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.Timer
import kotlin.concurrent.timer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.prauga.recorder.RecorderApplication
import org.prauga.recorder.audio.EngineRecorder
import org.prauga.recorder.common.MS_PER_SECOND
import org.prauga.recorder.models.UiStatus
import org.prauga.recorder.repository.RecordingsRepository
import org.prauga.recorder.transcription.LiveTranscriptionSink
import org.prauga.recorder.transcription.ModelManager
import org.prauga.recorder.transcription.SpeechSession
import org.prauga.recorder.transcription.Transcriber
import org.prauga.recorder.transcription.TranscriptionService
import org.prauga.recorder.utils.LocationHelper
import org.prauga.recorder.utils.PreferencesManager
import org.prauga.recorder.widget.RecorderWidget

@Suppress("TooManyFunctions") // Lifecycle, commands and callbacks of one recording
class SoundRecorderService : LifecycleService() {
    private val preferencesManager by lazy { PreferencesManager(this) }
    private val notifications by lazy { RecordingNotifications(this) }
    private val guards by lazy { RecordingGuards(this) }
    private val locationHelper by lazy { LocationHelper(this) }
    private val audioManager by lazy { getSystemService(AudioManager::class.java) }

    private val handler: Handler =
        object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(msg: Message) {
                when (msg.what) {
                    MSG_REGISTER_CLIENT -> registerClient(msg.replyTo)
                    MSG_UNREGISTER_CLIENT -> clients.unregister(msg.replyTo.binder)
                    else -> super.handleMessage(msg)
                }
            }
        }
    private val messenger = Messenger(handler)
    private val clients = RecorderClients(handler)

    private var recorder: EngineRecorder? = null
    private var recordFile: File? = null
    private var liveTranscription: LiveTranscriptionSink? = null
    private var recordLocation: Location? = null
    private var amplitudeTimer: Timer? = null
    private var elapsedTimeTimer: Timer? = null
    private var status = UiStatus.READY
    private var pausedForCall = false
    private var micSilenced = false

    @Volatile private var elapsedTime = 0L

    /** Pause while a call holds the audio path; resume if we were the ones who paused. */
    private val modeListener = AudioManager.OnModeChangedListener { mode ->
        val inCall = mode in CALL_MODES
        if (inCall && status == UiStatus.RECORDING) {
            pausedForCall = pauseRecording()
        } else if (!inCall && pausedForCall) {
            pausedForCall = false
            resumeRecording()
        }
    }

    private val recordingCallback =
        object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
                val session = recorder?.audioSessionId ?: return
                val silenced = configs.any {
                    it.clientAudioSessionId == session && it.isClientSilenced
                }
                if (silenced != micSilenced) {
                    micSilenced = silenced
                    updateNotification()
                }
            }
        }

    private val shutdownReceiver: BroadcastReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                stopRecording()
            }
        }

    override fun onBind(intent: Intent): IBinder {
        super.onBind(intent)
        return messenger.binder
    }

    override fun onCreate() {
        super.onCreate()

        ContextCompat.registerReceiver(
            this,
            shutdownReceiver,
            IntentFilter(Intent.ACTION_SHUTDOWN),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        audioManager.addOnModeChangedListener(mainExecutor, modeListener)
        audioManager.registerAudioRecordingCallback(recordingCallback, handler)
        notifications.createChannel()
    }

    override fun onDestroy() {
        unregisterReceiver(shutdownReceiver)
        audioManager.removeOnModeChangedListener(modeListener)
        audioManager.unregisterAudioRecordingCallback(recordingCallback)
        stopTimers()
        clients.unregisterAll()
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val handled =
            when (intent?.action) {
                ACTION_START -> intent.getStringExtra(EXTRA_FILE_NAME)?.let(::startRecording)
                ACTION_STOP -> stopRecording()
                ACTION_PAUSE -> pauseRecording()
                ACTION_RESUME -> resumeRecording()
                else -> false
            }
        return if (handled == true) START_STICKY else START_NOT_STICKY
    }

    private fun startRecording(fileName: String): Boolean {
        val permitted =
            checkSelfPermission(permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!permitted || status != UiStatus.READY) {
            Log.e(TAG, "Can't record: permitted=$permitted status=$status")
            return false
        }

        val recorder =
            EngineRecorder(
                preferencesManager.qualityConfig,
                preferredInputDevice(),
                preferencesManager.clearVoice,
            )
        liveTranscription = createLiveTranscription()?.also { recorder.extraSinks.add(it) }
        val file = begin(recorder, fileName)
        if (file == null) {
            reset()
        } else {
            this.recorder = recorder
            recordFile = file
            recordLocation = locationHelper.currentLocation
            pausedForCall = false
            elapsedTime = 0
            setStatus(UiStatus.RECORDING)
            clients.send(MSG_TIME_ELAPSED, elapsedTime)
            startTimers()
            startForeground(
                RecordingNotifications.RECORDING_ID,
                notifications.recording(elapsedTime, paused = false, micSilenced),
            )
        }
        return file != null
    }

    /** Starts capturing into a new file; null when the microphone or the storage isn't usable. */
    @RequiresPermission(permission.RECORD_AUDIO)
    private fun begin(recorder: EngineRecorder, fileName: String): File? =
        try {
            createNewAudioFile(fileName, recorder.fileExtension).also(recorder::startRecording)
        } catch (e: IOException) {
            startFailed(e)
        } catch (e: IllegalStateException) {
            startFailed(e)
        } catch (e: UnsupportedOperationException) {
            startFailed(e)
        }

    private fun startFailed(cause: Exception): File? {
        Log.e(TAG, "Error while starting the recorder", cause)
        return null
    }

    private fun createLiveTranscription(): LiveTranscriptionSink? =
        if (preferencesManager.transcribe && ModelManager.speechModel(this) != null) {
            LiveTranscriptionSink({ SpeechSession.open(applicationContext) }) { text ->
                clients.send(MSG_TRANSCRIPT, text)
            }
        } else {
            null
        }

    private fun preferredInputDevice(): AudioDeviceInfo? =
        audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull {
            it.id == preferencesManager.inputDeviceId
        }

    private fun stopRecording(): Boolean {
        val recorder = recorder
        val file = recordFile
        if (recorder == null || file == null || status == UiStatus.SAVING) {
            Log.e(TAG, "Nothing to stop")
            return false
        }
        stopTimers()
        setStatus(UiStatus.SAVING)
        lifecycleScope.launch {
            val captured = withContext(Dispatchers.IO) { recorder.stopRecording() }
            if (captured) save(recorder, file) else reset()
        }
        return true
    }

    private suspend fun save(recorder: EngineRecorder, file: File) {
        val uri =
            RecordingsRepository.addRecordingToContentProvider(
                    this,
                    file,
                    recorder.mimeType,
                    preferencesManager.qualityPreset.key,
                )
                ?.let(Uri::parse)
        if (uri == null) {
            Log.e(TAG, "Failed to save recording")
            reset()
            return
        }
        saveLocation(uri, file.name)
        analyse(uri, file.name)
        preferencesManager.lastItemUri = uri
        reset()
        notifications.showFinished(uri, recorder.mimeType, elapsedTime)
    }

    private fun stopForGuard(reason: Int) {
        if (status == UiStatus.READY) return
        Log.w(TAG, "Stopping: ${getString(reason)}")
        stopRecording()
        notifications.showGuard(reason)
    }

    /** Saves the live transcript, then queues the remaining analysis (or the transcription). */
    private fun analyse(uri: Uri, title: String) {
        val utterances = liveTranscription?.utterances.orEmpty()
        if (utterances.isNotEmpty()) {
            RecorderApplication.appScope.launch {
                Transcriber.save(applicationContext, ContentUris.parseId(uri), title, utterances)
                TranscriptionService.enqueue(applicationContext, uri)
            }
        } else if (preferencesManager.transcribe || ModelManager.taggerFile(this) != null) {
            TranscriptionService.enqueue(this, uri)
        }
    }

    private fun saveLocation(uri: Uri, title: String) {
        val location = recordLocation ?: return
        RecorderApplication.appScope.launch {
            RecordingsRepository.setLocation(
                applicationContext,
                ContentUris.parseId(uri),
                location.latitude,
                location.longitude,
                locationHelper.describe(location),
                title,
            )
        }
    }

    private fun pauseRecording(): Boolean {
        val paused = status == UiStatus.RECORDING && recorder?.pauseRecording() == true
        if (paused) {
            stopTimers()
            clients.send(MSG_SOUND_AMPLITUDE, 0)
            setStatus(UiStatus.PAUSED)
            updateNotification()
        } else {
            Log.w(TAG, "Can't pause while $status")
        }
        return paused
    }

    private fun resumeRecording(): Boolean {
        val resumed = status == UiStatus.PAUSED && recorder?.resumeRecording() == true
        if (resumed) {
            startTimers()
            setStatus(UiStatus.RECORDING)
            updateNotification()
        } else {
            Log.w(TAG, "Can't resume while $status")
        }
        return resumed
    }

    /** Back to idle, whether the recording was saved, failed or never started. */
    private fun reset() {
        recorder = null
        recordFile = null
        recordLocation = null
        liveTranscription = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        setStatus(UiStatus.READY)
    }

    private fun createNewAudioFile(fileName: String, extension: String): File {
        val directory =
            getExternalFilesDir(Environment.DIRECTORY_RECORDINGS)
                ?: throw IOException("No external files dir")
        return directory.resolve(String.format(Locale.ROOT, fileName, extension))
    }

    private fun startTimers() {
        val directory = recordFile?.parentFile
        elapsedTimeTimer =
            timer("ElapsedTime", initialDelay = MS_PER_SECOND, period = MS_PER_SECOND) {
                val reason = guards.stopReason(directory)
                if (reason != null) {
                    cancel()
                    handler.post { stopForGuard(reason) }
                } else {
                    elapsedTime++
                    clients.send(MSG_TIME_ELAPSED, elapsedTime)
                    handler.post(::updateNotification)
                }
            }
        amplitudeTimer =
            timer("Amplitude", period = AMPLITUDE_PERIOD_MS) {
                recorder?.let { clients.send(MSG_SOUND_AMPLITUDE, it.currentAmplitude) }
            }
    }

    private fun stopTimers() {
        elapsedTimeTimer?.cancel()
        elapsedTimeTimer = null
        amplitudeTimer?.cancel()
        amplitudeTimer = null
    }

    private fun registerClient(client: Messenger) {
        if (!clients.register(client)) return
        clients.send(client, MSG_UI_STATUS, status)
        if (status != UiStatus.READY) clients.send(client, MSG_TIME_ELAPSED, elapsedTime)
    }

    private fun setStatus(newStatus: UiStatus) {
        status = newStatus
        val recording = newStatus != UiStatus.READY
        if (recording != isRecording) {
            isRecording = recording
            RecordTileService.refresh(this)
            RecorderWidget.refresh(this)
        }
        clients.send(MSG_UI_STATUS, newStatus)
    }

    private fun updateNotification() {
        if (status == UiStatus.RECORDING || status == UiStatus.PAUSED) {
            notifications.showRecording(elapsedTime, status == UiStatus.PAUSED, micSilenced)
        }
    }

    companion object {
        private const val TAG = "SoundRecorderService"

        @Volatile
        var isRecording = false
            private set

        const val ACTION_START = "START"
        const val ACTION_STOP = "STOP"
        const val ACTION_PAUSE = "PAUSE"
        const val ACTION_RESUME = "RESUME"

        const val MSG_REGISTER_CLIENT = 0
        const val MSG_UNREGISTER_CLIENT = 1
        const val MSG_UI_STATUS = 2
        const val MSG_SOUND_AMPLITUDE = 3
        const val MSG_TIME_ELAPSED = 4
        const val MSG_TRANSCRIPT = 5

        const val EXTRA_FILE_NAME = "extra_filename"
        private const val AMPLITUDE_PERIOD_MS = 60L

        private val CALL_MODES =
            setOf(
                AudioManager.MODE_IN_CALL,
                AudioManager.MODE_IN_COMMUNICATION,
                AudioManager.MODE_CALL_SCREENING,
                AudioManager.MODE_CALL_REDIRECT,
                AudioManager.MODE_COMMUNICATION_REDIRECT,
            )
    }
}
