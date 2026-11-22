package com.francois.dualsound.beats

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.GridLayout
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.francois.dualsound.R
import com.francois.dualsound.databinding.ActivityBeatsBinding
import com.google.android.material.button.MaterialButton
import java.util.concurrent.Executors
import kotlin.math.roundToInt

class BeatsActivity : AppCompatActivity() {

    private lateinit var b: ActivityBeatsBinding
    private val engine = AudioEngine()
    private val worker = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())

    private var song: Stereo? = null
    private var songName = "musique"
    private var analysis: AnalysisResult? = null
    private var slices: SliceSet? = null
    private var selected = -1
    private var padPage = 0
    private val padButtons = ArrayList<MaterialButton>()

    private val pattern = Pattern()
    private var loopPlaying = false
    private var loopStepFrames = pattern.stepFrames
    private var mixPlaying = false
    private var updatingUi = false

    @Volatile private var recording = false

    private enum class Export { SLICE, MIX, LOOP }
    private var pendingExport = Export.SLICE

    private val pickAudio = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { loadSong(it) } }
    private val createWav = registerForActivityResult(ActivityResultContracts.CreateDocument("audio/wav")) { uri -> uri?.let { exportTo(it) } }
    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startRecording() else toast("Autorisation du micro refusée")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityBeatsBinding.inflate(layoutInflater)
        setContentView(b.root)
        engine.start()
        setupSource()
        setupWaveform()
        setupPads()
        setupSliceEditor()
        setupSequencer()
        setupMix()
        refreshAll()
        ui.post(ticker)
    }

    override fun onStop() {
        super.onStop()
        engine.stopAll(); loopPlaying = false; mixPlaying = false
        updateTransportButtons()
    }

    override fun onDestroy() {
        recording = false
        ui.removeCallbacksAndMessages(null)
        engine.release()
        worker.shutdownNow()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- Source

    private fun setupSource() {
        b.btnImport.setOnClickListener { pickAudio.launch(arrayOf("audio/*")) }
        b.btnRecord.setOnClickListener {
            if (recording) { recording = false; return@setOnClickListener }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startRecording()
            else micPermission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun loadSong(uri: Uri) {
        songName = displayName(uri).substringBeforeLast('.')
        busy("Lecture de « $songName »…")
        worker.execute {
            try {
                val s = AudioDecoder.decode(this, uri)
                onNewSong(s)
            } catch (e: Throwable) {
                ui.post { idle(); toast("Erreur : ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startRecording() {
        val minBuf = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.MIC, SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, 8192))
        } catch (e: Exception) { toast("Micro indisponible"); return }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); toast("Micro indisponible"); return }
        recording = true
        engine.stopAll()
        b.btnRecord.text = "■ Arrêter l'enregistrement"
        b.txtSongInfo.text = "🔴 Enregistrement… (max $MAX_SECONDS s)"
        Thread {
            val max = SR * MAX_SECONDS
            val data = FloatArray(max)
            val buf = ShortArray(2048)
            var n = 0
            rec.startRecording()
            while (recording && n < max) {
                val r = rec.read(buf, 0, buf.size)
                if (r <= 0) continue
                for (i in 0 until minOf(r, max - n)) data[n++] = buf[i] / 32768f
                if (n % (SR / 2) < r) { val sec = n / SR; ui.post { b.txtSongInfo.text = "🔴 Enregistrement… $sec s" } }
            }
            rec.stop(); rec.release()
            recording = false
            ui.post { b.btnRecord.text = "🎙 Enregistrer" }
            if (n < SR / 2) { ui.post { toast("Enregistrement trop court") ; refreshSongInfo() }; return@Thread }
            songName = "enregistrement"
            ui.post { busy("Analyse de l'enregistrement…") }
            worker.execute { onNewSong(Stereo.mono(data.copyOf(n)).normalizeIfLoud()) }
        }.start()
    }

    /** Appelé sur le thread de travail. */
    private fun onNewSong(s: Stereo) {
        ui.post { b.txtSongInfo.text = "Analyse du tempo, des coups et de la tonalité…" }
        val a = BeatAnalyzer.analyze(s)
        val mono = s.toMono()
        val set = SliceSet.build(s.frames, SliceMode.ONSETS, a, mono)
        ui.post {
            engine.stopAll(); loopPlaying = false; mixPlaying = false
            song = s; analysis = a; slices = set
            selected = if (set.count > 0) 0 else -1; padPage = 0
            if (a.bpm in 60f..220f) pattern.bpm = a.bpm
            // les anciennes pistes « morceau » ne correspondent plus à rien
            pattern.tracks.removeAll { it.source is SoundSource.Slice }
            b.waveform.setSong(s)
            b.waveform.beatOffset = a.beatOffset
            b.waveform.beatFrames = a.beatFrames
            idle()
            refreshAll()
            toast("${set.count} morceaux trouvés • ${a.bpm} BPM • ${a.keyName}")
        }
    }

    private fun refreshSongInfo() {
        val s = song; val a = analysis
        b.txtSongInfo.text = if (s == null) "Aucune musique. Importe un fichier audio de ton téléphone ou enregistre avec le micro."
        else "« $songName » • ${formatTime(s.frames)}" + (a?.let { " • ${it.bpm} BPM • ${it.keyName}" } ?: "") +
            (slices?.let { " • ${it.count} morceaux" } ?: "")
    }

    // ---------------------------------------------------------------- Forme d'onde

    private fun setupWaveform() {
        b.spinSliceMode.adapter = spinnerAdapter(SliceMode.values().map { it.label })
        b.waveform.onSliceTapped = { idx, _ -> if (idx >= 0) selectSlice(idx, play = false) }
        b.btnZoomIn.setOnClickListener { b.waveform.zoom(2.0) }
        b.btnZoomOut.setOnClickListener { b.waveform.zoom(0.5) }
        b.btnPlaySong.setOnClickListener {
            val s = song ?: return@setOnClickListener toast("Importe d'abord une musique")
            val from = b.waveform.cursor.coerceAtLeast(0)
            mixPlaying = false
            engine.play(s, 1f, TAG_SONG, from)
            updateTransportButtons()
        }
        b.btnStopSong.setOnClickListener { engine.stopTag(TAG_SONG); if (mixPlaying) { engine.setLoop(null); mixPlaying = false; loopPlaying = false }; updateTransportButtons() }
        b.btnAutoSlice.setOnClickListener {
            val s = song ?: return@setOnClickListener toast("Importe d'abord une musique")
            val mode = SliceMode.values()[b.spinSliceMode.selectedItemPosition]
            busy("Découpe…")
            worker.execute {
                val set = SliceSet.build(s.frames, mode, analysis, s.toMono())
                ui.post {
                    slices = set; selected = 0; padPage = 0
                    pattern.tracks.removeAll { it.source is SoundSource.Slice }
                    idle(); refreshAll(); loopChanged()
                    toast("${set.count} morceaux")
                }
            }
        }
        b.btnCutHere.setOnClickListener {
            val set = slices ?: return@setOnClickListener
            val c = b.waveform.cursor
            if (c < 0) return@setOnClickListener toast("Touche d'abord la forme d'onde à l'endroit à couper")
            val s = song ?: return@setOnClickListener
            if (set.addCut(BeatAnalyzer.snapToZero(s.l, c, 100))) { selected = set.indexAt(c); refreshAll(); loopChanged() }
            else toast("Trop près d'une autre coupe")
        }
        b.btnRemoveCut.setOnClickListener {
            val set = slices ?: return@setOnClickListener
            val c = b.waveform.cursor.takeIf { it >= 0 } ?: (if (selected >= 0) set.start(selected) else return@setOnClickListener)
            if (set.removeCutNear(c)) { selected = set.indexAt(c).coerceAtMost(set.count - 1); fixSliceTracks(); refreshAll(); loopChanged() }
        }
    }

    /** Après suppression d'une coupe, les pistes qui visent un morceau disparu sont recalées. */
    private fun fixSliceTracks() {
        val n = slices?.count ?: 0
        pattern.tracks.removeAll { (it.source as? SoundSource.Slice)?.index?.let { i -> i >= n } ?: false }
    }

    // ---------------------------------------------------------------- Pads

    private fun setupPads() {
        val size = (resources.displayMetrics.widthPixels - 80 * resources.displayMetrics.density) / 4
        for (i in 0 until 16) {
            val btn = MaterialButton(this).apply {
                textSize = 12f
                insetTop = 0; insetBottom = 0
                layoutParams = GridLayout.LayoutParams().apply {
                    width = size.toInt(); height = (size * 0.85f).toInt()
                    setMargins(4, 4, 4, 4)
                }
                setOnClickListener { val idx = padPage * 16 + i; if (idx < (slices?.count ?: 0)) selectSlice(idx, play = true) }
                setOnLongClickListener {
                    val idx = padPage * 16 + i
                    if (idx < (slices?.count ?: 0)) {
                        val t = Track("Morceau ${idx + 1}", SoundSource.Slice(idx), volume = 0.9f)
                        t.steps[0] = 60
                        pattern.tracks.add(t)
                        refreshSequencer(); loopChanged()
                        toast("Morceau ${idx + 1} ajouté au séquenceur")
                    }
                    true
                }
            }
            padButtons.add(btn); b.padGrid.addView(btn)
        }
        b.btnPadPrev.setOnClickListener { if (padPage > 0) { padPage--; refreshPads() } }
        b.btnPadNext.setOnClickListener { if ((padPage + 1) * 16 < (slices?.count ?: 0)) { padPage++; refreshPads() } }
    }

    private fun refreshPads() {
        val set = slices
        val count = set?.count ?: 0
        val pages = maxOf(1, (count + 15) / 16)
        padPage = padPage.coerceIn(0, pages - 1)
        b.txtPadPage.text = "${padPage + 1}/$pages"
        for ((i, btn) in padButtons.withIndex()) {
            val idx = padPage * 16 + i
            if (set != null && idx < count) {
                btn.visibility = View.VISIBLE
                btn.text = "${idx + 1}\n${"%.2f".format((set.end(idx) - set.start(idx)) / SR.toFloat())}s"
                val color = if (idx == selected) R.color.accent2 else R.color.accent
                btn.backgroundTintList = ColorStateList.valueOf(getColor(color))
                btn.alpha = if (set.params[idx] != SliceParams()) 1f else 0.85f
            } else {
                btn.visibility = View.INVISIBLE
            }
        }
    }

    private fun selectSlice(idx: Int, play: Boolean) {
        val set = slices ?: return
        if (idx !in 0 until set.count) return
        selected = idx
        padPage = idx / 16
        b.waveform.selected = idx
        b.waveform.focusSlice(idx)
        refreshPads(); refreshSliceEditor()
        if (play) previewSlice()
    }

    private fun previewSlice() {
        val s = song ?: return; val set = slices ?: return
        if (selected !in 0 until set.count) return
        val idx = selected
        worker.execute {
            val r = SliceRenderer.render(s, set, idx, analysis?.bpm ?: pattern.bpm)
            engine.play(r, 1f, TAG_SLICE)
        }
    }

    // ---------------------------------------------------------------- Édition d'un morceau

    private val stutterValues = intArrayOf(1, 2, 4, 8)

    private fun setupSliceEditor() {
        b.spinStutter.adapter = spinnerAdapter(listOf("Aucune", "×2", "×4", "×8"))
        fun bind(seek: SeekBar, apply: (SliceParams, Int) -> Unit) {
            seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, v: Int, fromUser: Boolean) {
                    if (!fromUser || updatingUi) return
                    currentParams()?.let { apply(it, v); refreshSliceLabels() }
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) { if (currentParams() != null) { previewSlice(); refreshPads(); loopChanged() } }
            })
        }
        bind(b.seekGain) { p, v -> p.gain = v / 100f }
        bind(b.seekPitch) { p, v -> p.semitones = v - 24 }
        bind(b.seekLowpass) { p, v -> p.lowpass = v / 100f }
        bind(b.seekFadeIn) { p, v -> p.fadeInMs = v }
        bind(b.seekFadeOut) { p, v -> p.fadeOutMs = v }
        bind(b.seekEcho) { p, v -> p.echo = v / 100f }
        b.switchReverse.setOnCheckedChangeListener { _, checked ->
            if (updatingUi) return@setOnCheckedChangeListener
            currentParams()?.let { it.reverse = checked; previewSlice(); refreshPads(); loopChanged() }
        }
        b.spinStutter.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                if (updatingUi) return
                currentParams()?.let { if (it.stutter != stutterValues[pos]) { it.stutter = stutterValues[pos]; previewSlice(); refreshPads(); loopChanged() } }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        b.btnPreviewSlice.setOnClickListener { previewSlice() }
        b.btnResetSlice.setOnClickListener {
            val set = slices ?: return@setOnClickListener
            if (selected in 0 until set.count) { set.params[selected] = SliceParams(); refreshSliceEditor(); refreshPads(); loopChanged() }
        }
        b.btnExportSlice.setOnClickListener {
            if (currentParams() == null) return@setOnClickListener toast("Choisis un morceau")
            pendingExport = Export.SLICE
            createWav.launch("${songName}_morceau${selected + 1}.wav")
        }
    }

    private fun currentParams(): SliceParams? = slices?.let { if (selected in 0 until it.count) it.params[selected] else null }

    private fun refreshSliceEditor() {
        val set = slices
        val p = currentParams()
        val enabled = p != null
        listOf(b.seekGain, b.seekPitch, b.seekLowpass, b.seekFadeIn, b.seekFadeOut, b.seekEcho, b.switchReverse, b.spinStutter,
            b.btnPreviewSlice, b.btnResetSlice, b.btnExportSlice).forEach { it.isEnabled = enabled }
        if (p == null || set == null) { b.txtSliceInfo.text = "Aucun morceau sélectionné"; refreshSliceLabels(); return }
        updatingUi = true
        b.seekGain.progress = (p.gain * 100).roundToInt()
        b.seekPitch.progress = p.semitones + 24
        b.seekLowpass.progress = (p.lowpass * 100).roundToInt()
        b.seekFadeIn.progress = p.fadeInMs
        b.seekFadeOut.progress = p.fadeOutMs
        b.seekEcho.progress = (p.echo * 100).roundToInt()
        b.switchReverse.isChecked = p.reverse
        b.spinStutter.setSelection(stutterValues.indexOf(p.stutter).coerceAtLeast(0))
        updatingUi = false
        b.txtSliceInfo.text = "Morceau ${selected + 1}/${set.count} • de ${formatTime(set.start(selected))} à ${formatTime(set.end(selected))}"
        refreshSliceLabels()
    }

    private fun refreshSliceLabels() {
        val p = currentParams() ?: SliceParams()
        b.lblSeekGain.text = "Volume : ${(p.gain * 100).roundToInt()} %"
        b.lblSeekPitch.text = "Hauteur : ${if (p.semitones > 0) "+" else ""}${p.semitones} demi-tons"
        b.lblSeekLowpass.text = "Filtre (étouffer) : " + if (p.lowpass >= 0.99f) "aucun" else "${(100 - p.lowpass * 100).roundToInt()} %"
        b.lblSeekFadeIn.text = "Fondu d'entrée : ${p.fadeInMs} ms"
        b.lblSeekFadeOut.text = "Fondu de sortie : ${p.fadeOutMs} ms"
        b.lblSeekEcho.text = "Écho : ${(p.echo * 100).roundToInt()} %"
    }

    // ---------------------------------------------------------------- Séquenceur

    private fun setupSequencer() {
        b.sequencer.pattern = pattern
        b.sequencer.defaultNoteFor = { t -> defaultNote(t.source) }
        b.sequencer.onChanged = { loopChanged() }
        b.sequencer.onTrackLabelTapped = { row -> trackMenu(row) }
        b.spinStyle.adapter = spinnerAdapter(BeatStyle.values().map { it.label })

        b.seekBpm.setOnSeekBarChangeListener(simpleSeek { v ->
            pattern.bpm = 60f + v; refreshSeqLabels()
        })
        b.seekSwing.setOnSeekBarChangeListener(simpleSeek { v -> pattern.swing = v / 100f; refreshSeqLabels() })

        b.btnPlayLoop.setOnClickListener {
            engine.stopTag(TAG_SONG); mixPlaying = false
            loopPlaying = true; renderLoop(startFromZero = true); updateTransportButtons()
        }
        b.btnStopLoop.setOnClickListener { engine.setLoop(null); loopPlaying = false; if (mixPlaying) { engine.stopTag(TAG_SONG); mixPlaying = false }; updateTransportButtons() }
        b.btnClearSeq.setOnClickListener { pattern.clearAll(); refreshSequencer(); loopChanged() }
        b.btnAddTrack.setOnClickListener {
            chooseSound("Nouvelle piste") { src, name ->
                pattern.tracks.add(Track(name, src)); refreshSequencer(); loopChanged()
            }
        }
        val rnd = kotlin.random.Random.Default
        fun style() = BeatStyle.values()[b.spinStyle.selectedItemPosition]
        fun key() = (analysis?.keyRoot ?: 9) to (analysis?.keyMinor ?: true)
        b.btnGenDrums.setOnClickListener {
            val st = style()
            Generator.drums(pattern, st, rnd)
            if (song == null && st.bpm > 0) pattern.bpm = st.bpm
            refreshSequencer(); loopChanged()
        }
        b.btnGenRemix.setOnClickListener {
            if (slices == null) return@setOnClickListener toast("Importe et découpe d'abord une musique")
            Generator.remix(pattern, slices, rnd); refreshSequencer(); loopChanged()
        }
        b.btnGenBass.setOnClickListener { val (r, m) = key(); Generator.bass(pattern, r, m, rnd); refreshSequencer(); loopChanged() }
        b.btnGenMelody.setOnClickListener { val (r, m) = key(); Generator.melody(pattern, r, m, rnd); refreshSequencer(); loopChanged() }
        b.btnGenPad.setOnClickListener { val (r, m) = key(); Generator.pad(pattern, r, m); refreshSequencer(); loopChanged() }
        b.btnGenAll.setOnClickListener {
            val (r, m) = key(); val st = style()
            Generator.drums(pattern, st, rnd)
            if (song == null && st.bpm > 0) pattern.bpm = st.bpm
            Generator.bass(pattern, r, m, rnd)
            Generator.melody(pattern, r, m, rnd)
            if (slices != null) Generator.remix(pattern, slices, rnd)
            refreshSequencer(); loopChanged()
            if (!loopPlaying && !mixPlaying) b.btnPlayLoop.performClick()
        }
    }

    private fun defaultNote(src: SoundSource): Int {
        val root = analysis?.keyRoot ?: 9
        return when ((src as? SoundSource.Synth)?.type) {
            SynthType.BASS -> 36 + root
            SynthType.PLUCK -> 60 + root
            SynthType.PAD -> 48 + root
            else -> 60
        }
    }

    private fun trackMenu(row: Int) {
        val t = pattern.tracks.getOrNull(row) ?: return
        val items = arrayOf("Changer le son…", "Volume…", "Gauche / droite…", "Monter d'un demi-ton", "Descendre d'un demi-ton", "Vider la ligne", "Supprimer la piste")
        AlertDialog.Builder(this).setTitle(t.name).setItems(items) { _, which ->
            when (which) {
                0 -> chooseSound("Son de « ${t.name} »") { src, name -> t.source = src; t.name = name; refreshSequencer(); loopChanged() }
                1 -> choose("Volume", listOf(0.25f, 0.5f, 0.7f, 0.85f, 1f, 1.25f), { "${(it * 100).roundToInt()} %" }) { t.volume = it; loopChanged() }
                2 -> choose("Position", listOf(-0.8f, -0.4f, 0f, 0.4f, 0.8f), { if (it == 0f) "Centre" else if (it < 0) "Gauche ${(-it * 100).roundToInt()} %" else "Droite ${(it * 100).roundToInt()} %" }) { t.pan = it; loopChanged() }
                3, 4 -> { val d = if (which == 3) 1 else -1; for (i in 0 until STEPS) if (t.steps[i] != OFF) t.steps[i] = (t.steps[i] + d).coerceIn(24, 96); refreshSequencer(); loopChanged() }
                5 -> { t.clear(); refreshSequencer(); loopChanged() }
                6 -> { pattern.tracks.removeAt(row); refreshSequencer(); loopChanged() }
            }
        }.show()
    }

    private fun chooseSound(title: String, done: (SoundSource, String) -> Unit) {
        val options = ArrayList<Pair<SoundSource, String>>()
        SynthType.values().forEach { options.add(SoundSource.Synth(it) to it.label) }
        val n = slices?.count ?: 0
        for (i in 0 until n) options.add(SoundSource.Slice(i) to "Morceau ${i + 1}")
        AlertDialog.Builder(this).setTitle(title)
            .setItems(options.map { it.second }.toTypedArray()) { _, w -> done(options[w].first, options[w].second) }
            .show()
    }

    private fun <T> choose(title: String, values: List<T>, label: (T) -> String, done: (T) -> Unit) {
        AlertDialog.Builder(this).setTitle(title)
            .setItems(values.map(label).toTypedArray()) { _, w -> done(values[w]) }.show()
    }

    private fun refreshSequencer() {
        b.sequencer.pattern = pattern
        b.sequencer.requestLayout(); b.sequencer.invalidate()
        updatingUi = true
        b.seekBpm.progress = (pattern.bpm - 60).roundToInt().coerceIn(0, 160)
        b.seekSwing.progress = (pattern.swing * 100).roundToInt()
        updatingUi = false
        refreshSeqLabels()
    }

    private fun refreshSeqLabels() {
        val detected = analysis?.bpm
        b.lblSeekBpm.text = "Tempo : ${"%.1f".format(pattern.bpm)} BPM" + (detected?.let { " (musique : $it)" } ?: "")
        b.lblSeekSwing.text = "Swing : ${(pattern.swing * 100).roundToInt()} %"
    }

    private var loopRenderPending = false

    /** Le séquenceur a changé : on recalcule la boucle si elle joue. */
    private fun loopChanged() {
        if (loopPlaying || mixPlaying) renderLoop(startFromZero = false)
    }

    private fun renderLoop(startFromZero: Boolean) {
        if (loopRenderPending && !startFromZero) return
        loopRenderPending = true
        ui.postDelayed({
            loopRenderPending = false
            val s = song; val set = slices
            val bpm = if (mixPlaying) (analysis?.bpm ?: pattern.bpm) else pattern.bpm
            val vol = if (mixPlaying) b.seekBeatVol.progress / 100f else 1f
            val snap = pattern.snapshot()
            worker.execute {
                val loop = SequencerRenderer.render(snap, s, set, bpm)
                ui.post {
                    if (!loopPlaying && !mixPlaying) return@post
                    loopStepFrames = SR * 60.0 / bpm / 4
                    if (startFromZero) engine.setLoop(loop, vol, 0) else engine.setLoop(loop, vol)
                }
            }
        }, if (startFromZero) 0L else 60L)
    }

    // ---------------------------------------------------------------- Mix

    private fun setupMix() {
        b.seekSongVol.progress = 80; b.seekBeatVol.progress = 70
        val labels = { b.lblSeekSongVol.text = "Volume musique : ${b.seekSongVol.progress} %"; b.lblSeekBeatVol.text = "Volume rythme : ${b.seekBeatVol.progress} %" }
        labels()
        b.seekSongVol.setOnSeekBarChangeListener(simpleSeek { labels() })
        b.seekBeatVol.setOnSeekBarChangeListener(simpleSeek { labels() })
        b.btnPlayMix.setOnClickListener {
            val s = song ?: return@setOnClickListener toast("Importe d'abord une musique")
            val a = analysis ?: return@setOnClickListener
            busy("Préparation du mix…")
            val songVol = b.seekSongVol.progress / 100f; val beatVol = b.seekBeatVol.progress / 100f
            val set = slices
            val snap = pattern.snapshot()
            worker.execute {
                val loop = SequencerRenderer.render(snap, s, set, a.bpm)
                ui.post {
                    idle()
                    loopStepFrames = SR * 60.0 / a.bpm / 4
                    engine.playSongWithLoop(s, songVol, loop, beatVol, -a.beatOffset, TAG_SONG)
                    mixPlaying = true; loopPlaying = false
                    updateTransportButtons()
                }
            }
        }
        b.btnStopMix.setOnClickListener { engine.stopTag(TAG_SONG); engine.setLoop(null); mixPlaying = false; loopPlaying = false; updateTransportButtons() }
        b.btnExportMix.setOnClickListener {
            if (song == null) return@setOnClickListener toast("Importe d'abord une musique")
            pendingExport = Export.MIX; createWav.launch("${songName}_remix.wav")
        }
        b.btnExportLoop.setOnClickListener { pendingExport = Export.LOOP; createWav.launch("boucle_${pattern.bpm.roundToInt()}bpm.wav") }
    }

    private fun exportTo(uri: Uri) {
        val kind = pendingExport
        val s = song; val set = slices; val a = analysis
        val songVol = b.seekSongVol.progress / 100f; val beatVol = b.seekBeatVol.progress / 100f
        val idx = selected
        val snap = pattern.snapshot()
        busy("Export en WAV…")
        worker.execute {
            try {
                contentResolver.openOutputStream(uri)!!.buffered().use { out ->
                    when (kind) {
                        Export.SLICE -> WavWriter.write(out, SliceRenderer.render(s!!, set!!, idx, a?.bpm ?: pattern.bpm))
                        Export.LOOP -> {
                            val loop = SequencerRenderer.render(snap, s, set)
                            WavWriter.write(out, loop.frames * 4) { start, l, r, n ->
                                for (i in 0 until n) { val p = (start + i) % loop.frames; l[i] = loop.l[p]; r[i] = loop.r[p] }
                            }
                        }
                        Export.MIX -> {
                            val song0 = s!!
                            val bpm = a?.bpm ?: snap.bpm
                            val loop = SequencerRenderer.render(snap, song0, set, bpm)
                            val off = a?.beatOffset ?: 0
                            WavWriter.write(out, song0.frames) { start, l, r, n ->
                                for (i in 0 until n) {
                                    val f = start + i
                                    val p = Math.floorMod(f - off, loop.frames)
                                    l[i] = song0.l[f] * songVol + loop.l[p] * beatVol
                                    r[i] = song0.r[f] * songVol + loop.r[p] * beatVol
                                }
                            }
                        }
                    }
                }
                ui.post { idle(); toast("Fichier WAV enregistré ✔") }
            } catch (e: Throwable) {
                ui.post { idle(); toast("Échec de l'export : ${e.message}") }
            }
        }
    }

    // ---------------------------------------------------------------- Divers

    private val ticker = object : Runnable {
        override fun run() {
            val pos = engine.positionOf(TAG_SONG)
            b.waveform.playhead = pos
            val lp = engine.loopPosition
            b.sequencer.currentStep = if (lp >= 0 && (loopPlaying || mixPlaying)) ((lp / loopStepFrames).toInt() % STEPS) else -1
            if (pos < 0 && mixPlaying) { mixPlaying = false; engine.setLoop(null); updateTransportButtons() }
            ui.postDelayed(this, 33)
        }
    }

    private fun updateTransportButtons() {
        b.btnPlayLoop.text = if (loopPlaying) "⟳ En boucle" else "▶ Boucle"
        b.btnPlayMix.text = if (mixPlaying) "⟳ Mix en cours" else "▶ Écouter le mix"
    }

    private fun refreshAll() {
        b.waveform.slices = slices
        b.waveform.selected = selected
        refreshSongInfo(); refreshPads(); refreshSliceEditor(); refreshSequencer()
        val has = song != null
        listOf(b.btnPlaySong, b.btnStopSong, b.btnAutoSlice, b.btnCutHere, b.btnRemoveCut, b.btnZoomIn, b.btnZoomOut,
            b.btnGenRemix, b.btnPlayMix, b.btnExportMix).forEach { it.isEnabled = has }
    }

    private fun busy(msg: String) {
        b.progress.visibility = View.VISIBLE
        b.txtSongInfo.text = msg
        b.btnImport.isEnabled = false
    }

    private fun idle() {
        b.progress.visibility = View.GONE
        b.btnImport.isEnabled = true
        refreshSongInfo()
    }

    private fun spinnerAdapter(items: List<String>) =
        object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, items) {
            override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View =
                super.getView(position, convertView, parent).also { (it as TextView).setTextColor(getColor(R.color.text_primary)) }
        }.apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

    private fun simpleSeek(onChange: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(sb: SeekBar, v: Int, fromUser: Boolean) { if (!updatingUi) onChange(v) }
        override fun onStartTrackingTouch(sb: SeekBar) {}
        override fun onStopTrackingTouch(sb: SeekBar) { loopChanged() }
    }

    private fun displayName(uri: Uri): String {
        var name = uri.lastPathSegment ?: "musique"
        runCatching {
            contentResolver.query(uri, null, null, null, null)?.use { c ->
                val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (i >= 0 && c.moveToFirst()) name = c.getString(i)
            }
        }
        return name
    }

    private fun formatTime(frames: Int): String {
        val sec = frames / SR.toFloat()
        return "%d:%05.2f".format((sec / 60).toInt(), sec % 60)
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    companion object {
        private const val TAG_SONG = "song"
        private const val TAG_SLICE = "slice"
    }
}
