package co.tinode.tindroid

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.floatingactionbutton.FloatingActionButton
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import co.tinode.tindroid.media.VxCard
import co.tinode.tindroid.services.GateApiClient
import io.livekit.android.LiveKit
import io.livekit.android.events.RoomEvent
import io.livekit.android.events.collect
import io.livekit.android.renderer.SurfaceViewRenderer
import io.livekit.android.room.Room
import io.livekit.android.room.track.Track
import io.livekit.android.room.track.VideoTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 2-4 participant group voice/video call screen powered by self-hosted LiveKit SFU.
 */
class GroupCallActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_TOPIC_NAME = "topic_name"
        const val EXTRA_ROOM_ID = "room_id"
        const val EXTRA_AUDIO_ONLY = "audio_only"
        const val EXTRA_TITLE = "title"
    }

    private lateinit var room: Room
    private var audioOnly: Boolean = false
    private var micEnabled: Boolean = true
    private var cameraEnabled: Boolean = true
    private var speakerOn: Boolean = true

    private lateinit var statusView: TextView
    private lateinit var btnMic: FloatingActionButton
    private lateinit var btnCamera: FloatingActionButton
    private lateinit var btnSpeaker: FloatingActionButton

    private val slots = mutableListOf<FrameLayout>()
    private val renderers = mutableListOf<SurfaceViewRenderer>()
    private val labels = mutableListOf<TextView>()
    private val remoteSlotMap = linkedMapOf<String, Int>()
    private val boundTracks = mutableMapOf<Int, VideoTrack>()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        val hasAudio = granted[Manifest.permission.RECORD_AUDIO] == true ||
            hasPermission(Manifest.permission.RECORD_AUDIO)
        if (!hasAudio) {
            Toast.makeText(this, R.string.group_call_permission_denied, Toast.LENGTH_LONG).show()
            finish()
            return@registerForActivityResult
        }
        startCallSession()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_group_call)

        audioOnly = intent.getBooleanExtra(EXTRA_AUDIO_ONLY, false)
        cameraEnabled = !audioOnly
        speakerOn = !audioOnly

        val title = intent.getStringExtra(EXTRA_TITLE) ?: getString(R.string.group_call_title)
        findViewById<TextView>(R.id.groupCallTitle).text = title
        statusView = findViewById(R.id.groupCallStatus)

        slots.addAll(
            listOf(
                findViewById(R.id.slot0),
                findViewById(R.id.slot1),
                findViewById(R.id.slot2),
                findViewById(R.id.slot3),
            )
        )
        renderers.addAll(
            listOf(
                findViewById(R.id.renderer0),
                findViewById(R.id.renderer1),
                findViewById(R.id.renderer2),
                findViewById(R.id.renderer3),
            )
        )
        labels.addAll(
            listOf(
                findViewById(R.id.label0),
                findViewById(R.id.label1),
                findViewById(R.id.label2),
                findViewById(R.id.label3),
            )
        )

        room = LiveKit.create(applicationContext)
        renderers.forEach { room.initVideoRenderer(it) }

        btnMic = findViewById(R.id.btnToggleMic)
        btnCamera = findViewById(R.id.btnToggleCamera)
        btnSpeaker = findViewById(R.id.btnToggleSpeaker)

        btnMic.setOnClickListener { toggleMic() }
        btnCamera.setOnClickListener { toggleCamera() }
        btnSpeaker.setOnClickListener { toggleSpeaker() }
        findViewById<View>(R.id.btnHangup).setOnClickListener { finish() }

        updateControlIcons()
        requestNeededPermissions()
    }

    private fun requestNeededPermissions() {
        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (!audioOnly) {
            needed.add(Manifest.permission.CAMERA)
        }
        val missing = needed.filter { !hasPermission(it) }
        if (missing.isEmpty()) {
            startCallSession()
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun hasPermission(perm: String): Boolean {
        return ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED
    }

    private fun startCallSession() {
        val rawRoomId = intent.getStringExtra(EXTRA_ROOM_ID)
            ?: intent.getStringExtra(EXTRA_TOPIC_NAME)
            ?: "private_room"
        val roomId = rawRoomId.replace(Regex("[^a-zA-Z0-9_-]"), "_")

        var displayName: String? = null
        val mePub: VxCard? = Cache.getTinode().getMeTopic<VxCard>()?.getPub()
        if (mePub != null && !mePub.fn.isNullOrBlank()) {
            displayName = mePub.fn
        }

        lifecycleScope.launch {
            try {
                val session = withContext(Dispatchers.IO) {
                    GateApiClient.fetchLiveKitToken(this@GroupCallActivity, roomId, displayName)
                } ?: throw IllegalStateException("Empty LiveKit session")

                launch { observeRoomEvents() }

                room.connect(session.wsUrl, session.token)
                statusView.text = getString(R.string.group_call_connected)

                // Show participants already in the room before we joined.
                for (remote in room.remoteParticipants.values) {
                    val key = remote.identity?.value ?: remote.sid.value
                    val slotIdx = allocateSlot(key, remote.name ?: key)
                    val videoTrack = remote.getTrackPublication(Track.Source.CAMERA)?.track as? VideoTrack
                    if (slotIdx in 1..3 && videoTrack != null) {
                        boundTracks[slotIdx]?.removeRenderer(renderers[slotIdx])
                        boundTracks[slotIdx] = videoTrack
                        videoTrack.addRenderer(renderers[slotIdx])
                    }
                }

                TindroidApp.setSpeakerphoneOn(speakerOn)
                room.localParticipant.setMicrophoneEnabled(micEnabled)
                if (!audioOnly) {
                    room.localParticipant.setCameraEnabled(true)
                    attachLocalVideo()
                }
            } catch (ex: Exception) {
                Toast.makeText(
                    this@GroupCallActivity,
                    ex.message ?: getString(R.string.action_failed),
                    Toast.LENGTH_LONG
                ).show()
                finish()
            }
        }
    }

    private suspend fun observeRoomEvents() {
        room.events.collect { event ->
            when (event) {
                is RoomEvent.ParticipantConnected -> {
                    allocateSlot(event.participant.identity?.value ?: event.participant.sid.value,
                        event.participant.name ?: event.participant.identity?.value ?: "Friend")
                }
                is RoomEvent.TrackSubscribed -> {
                    val participant = event.participant
                    val key = participant.identity?.value ?: participant.sid.value
                    val slotIdx = allocateSlot(key, participant.name ?: key)
                    val track = event.track
                    if (slotIdx in 1..3 && track is VideoTrack) {
                        boundTracks[slotIdx]?.removeRenderer(renderers[slotIdx])
                        boundTracks[slotIdx] = track
                        track.addRenderer(renderers[slotIdx])
                    }
                }
                is RoomEvent.TrackUnsubscribed -> {
                    val participant = event.participant
                    val key = participant.identity?.value ?: participant.sid.value
                    val slotIdx = remoteSlotMap[key]
                    if (slotIdx != null && event.track is VideoTrack) {
                        (event.track as VideoTrack).removeRenderer(renderers[slotIdx])
                        boundTracks.remove(slotIdx)
                    }
                }
                is RoomEvent.ParticipantDisconnected -> {
                    val key = event.participant.identity?.value ?: event.participant.sid.value
                    releaseSlot(key)
                }
                is RoomEvent.Disconnected -> {
                    statusView.text = getString(R.string.group_call_disconnected)
                }
                else -> {}
            }
        }
    }

    private fun attachLocalVideo() {
        val pub = room.localParticipant.getTrackPublication(Track.Source.CAMERA)
        val track = pub?.track as? VideoTrack ?: return
        boundTracks[0]?.removeRenderer(renderers[0])
        boundTracks[0] = track
        track.addRenderer(renderers[0])
    }

    private fun allocateSlot(participantKey: String, displayName: String): Int {
        remoteSlotMap[participantKey]?.let { existing ->
            labels[existing].text = displayName
            return existing
        }
        for (idx in 1..3) {
            if (!remoteSlotMap.containsValue(idx)) {
                remoteSlotMap[participantKey] = idx
                slots[idx].visibility = View.VISIBLE
                labels[idx].text = displayName
                return idx
            }
        }
        return -1
    }

    private fun releaseSlot(participantKey: String) {
        val idx = remoteSlotMap.remove(participantKey) ?: return
        boundTracks.remove(idx)?.removeRenderer(renderers[idx])
        slots[idx].visibility = View.GONE
    }

    private fun toggleMic() {
        micEnabled = !micEnabled
        lifecycleScope.launch {
            room.localParticipant.setMicrophoneEnabled(micEnabled)
        }
        updateControlIcons()
    }

    private fun toggleCamera() {
        cameraEnabled = !cameraEnabled
        lifecycleScope.launch {
            room.localParticipant.setCameraEnabled(cameraEnabled)
            if (cameraEnabled) {
                attachLocalVideo()
            } else {
                boundTracks.remove(0)?.removeRenderer(renderers[0])
            }
        }
        updateControlIcons()
    }

    private fun toggleSpeaker() {
        speakerOn = !speakerOn
        TindroidApp.setSpeakerphoneOn(speakerOn)
        updateControlIcons()
    }

    private fun updateControlIcons() {
        btnMic.alpha = if (micEnabled) 1.0f else 0.45f
        btnCamera.alpha = if (cameraEnabled) 1.0f else 0.45f
        btnSpeaker.alpha = if (speakerOn) 1.0f else 0.45f
    }

    override fun onDestroy() {
        boundTracks.forEach { (idx, track) ->
            try {
                track.removeRenderer(renderers[idx])
            } catch (_: Exception) {
            }
        }
        boundTracks.clear()
        try {
            room.disconnect()
            room.release()
        } catch (_: Exception) {
        }
        renderers.forEach {
            try {
                it.release()
            } catch (_: Exception) {
            }
        }
        TindroidApp.abandonAudioFocus()
        super.onDestroy()
    }
}
