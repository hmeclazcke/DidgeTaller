package ar.didgetaller.ui

import ar.didgetaller.R

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelStore
import androidx.navigation.NavHostController
import androidx.navigation.compose.rememberNavController
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import ar.didgetaller.TallerViewModel
import ar.didgetaller.SessionPhase
import ar.didgetaller.audio.MicrophoneEngine
import ar.didgetaller.core.*
import ar.didgetaller.data.RecordingStore
import org.json.JSONArray
import org.junit.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.io.File
import kotlin.math.*

/** Emulator only, isolated storage. PCM injection tests the real meter callback, not physical audio. */
class RecoveryUiTest {
    @get:Rule val compose=createAndroidComposeRule<ComponentActivity>()
    private lateinit var app:IsolatedApp
    private lateinit var vm:TallerViewModel
    private lateinit var nav:NavHostController
    private val owner=ViewModelStore()
    @Before fun setup(){
        assumeTrue("Emulator only",Build.HARDWARE in listOf("ranchu","goldfish"))
        app=IsolatedApp(InstrumentationRegistry.getInstrumentation().targetContext);app.clean()
    }
    private fun show(){
        compose.runOnUiThread {vm=TallerViewModel(app);owner.put("recovery",vm)}
        compose.setContent {nav=rememberNavController();TallerApp(vm,{}, {},{_,_,_->},nav)}
    }
    @After fun cleanup(){if(::vm.isInitialized)compose.runOnUiThread{owner.clear()};if(::app.isInitialized)app.clean()}
    private fun capture(name:String){
        compose.waitForIdle();InstrumentationRegistry.getInstrumentation().waitForIdleSync();android.os.SystemClock.sleep(350)
        val label=InstrumentationRegistry.getArguments().getString("studioLabel") ?: "v325"
        val file=File(compose.activity.getExternalFilesDir(null),"recovery/$label-$name.png").apply {parentFile!!.mkdirs()}
        val bitmap=InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        file.outputStream().use {bitmap.compress(Bitmap.CompressFormat.PNG,100,it)};bitmap.recycle()
    }
    private fun back(){Espresso.pressBackUnconditionally();compose.waitForIdle()}
    private fun library(){compose.onNodeWithContentDescription(uiText(R.string.ui_library)).performClick()}
    private fun open(item:RecordingStore.Session){compose.onNodeWithTag("session-${item.id}").performScrollTo().performClick();compose.onNodeWithTag("time-chart").performScrollTo()}

    @Test fun allSurfacesRenderVariationAndPeriodicityWithOriginalDataIntact(){
        val raw=(0..95).map {i->
            val hz=when(i){in 0..19->70.0;in 20..39->if(i%2==0)70.0 else 71.4;in 40..59->if(i%2==0)70.0 else 74.0;in 60..67->null;else->70.0}
            SessionAnalysis.Point(i*185L,hz,if(hz==null)0.0 else if(i>=68).73 else .97)
        }
        val item=RecordingStore(app).save(DeterministicPitchWav.encode(18000,
            DeterministicPitchWav.Section(0,3500,70.0),
            DeterministicPitchWav.Section(3500,7000,71.4),
            DeterministicPitchWav.Section(7000,8500,70.0),
            DeterministicPitchWav.Section(8500,10800,73.2),
            DeterministicPitchWav.Section(10800,12500,null),
            DeterministicPitchWav.Section(12500,18000,70.0)),raw)
        show();compose.runOnIdle {vm.renameSession(item,"Variación y periodicidad · serie sintética")}
        library();capture("colours-library");open(item)
        val heading=compose.onAllNodesWithText(uiText(R.string.ui_explore_audio)).onFirst()
            .performScrollTo().fetchSemanticsNode()
        assertEquals(heading.size.height.toFloat(),heading.boundsInRoot.height,1f)
        capture("session-heading")
        compose.onNodeWithTag("time-chart").performScrollTo();capture("colours-detail")
        val pixels=compose.onNodeWithTag("time-chart").captureToImage().toPixelMap()
        var supportedPixels=0
        for(x in 0 until pixels.width)for(y in 0 until pixels.height){
            val c=pixels[x,y]
            val target=androidx.compose.ui.graphics.Color(0xFF65C9D1)
            if(abs(c.red-target.red)<.01 && abs(c.green-target.green)<.01 && abs(c.blue-target.blue)<.01)supportedPixels++
        }
        assertTrue("The canonical component must reach actual Canvas pixels: $supportedPixels",supportedPixels>5)
        compose.onNodeWithTag("expand-plot").performScrollTo().performClick();capture("colours-fullscreen")
        val general=compose.onNodeWithTag("immersive-plot").fetchSemanticsNode().config[PlotWindow]
        compose.onNodeWithTag("viewer-tools").performClick()
        compose.onNodeWithText(uiText(R.string.ui_fitted_view)).performScrollTo().performClick();back()
        assertTrue(compose.onNodeWithTag("immersive-plot").fetchSemanticsNode().config[PlotWindow].y.span<general.y.span)
        capture("colours-fitted")
        compose.onNodeWithTag("viewer-tools").performClick()
        compose.onNodeWithTag("show-uncertain").performScrollTo().performClick();capture("colour-help")
        compose.runOnIdle {assertEquals(raw,RecordingStore(app).list().single().timeline)}
    }

    private fun endSyntheticCapture(mic:MicrophoneEngine) {
        val recording=TallerViewModel::class.java.getDeclaredField("recording").apply {isAccessible=true}.get(vm) as RecordingCoordinator
        mic.captureId?.let {recording.terminal(CaptureTerminal(it,null))}
    }

    @Suppress("UNCHECKED_CAST")
    private fun registerSyntheticCapture(mic:MicrophoneEngine) {
        // Register a worker identity, without opening hardware or creating a recording file.
        val previous=mic.captureId
        val recording=TallerViewModel::class.java.getDeclaredField("recording").apply {isAccessible=true}.get(vm) as RecordingCoordinator
        previous?.let {recording.terminal(CaptureTerminal(it,null))}
        val capture=RecordingCapture()
        MicrophoneEngine::class.java.getDeclaredField("capture").apply {isAccessible=true}.set(mic,capture)
        recording.monitorStarted(capture.id)
        TallerViewModel::class.java.getDeclaredMethod("registerCapture",CaptureId::class.java)
            .apply {isAccessible=true}.invoke(vm,capture.id)
    }

    @Suppress("UNCHECKED_CAST")
    @Test fun controlledPcmReachesLiveMeterAndProfilesResetWithoutGraphFiltering(){
        show()
        val config=compose.activity.resources.configuration
        val limited=config.fontScale>1.05f || config.screenHeightDp<500
        fun meter(profile:InstrumentProfile,hz:Double,weights:List<Double>,name:String){
            compose.runOnIdle {vm.selectInstrument(profile)}
            val f=TallerViewModel::class.java.getDeclaredField("mic").apply {isAccessible=true}
            val mic=f.get(vm) as MicrophoneEngine
            val callback=MicrophoneEngine::class.java.getDeclaredField("onReading").apply {isAccessible=true}.get(mic) as (ar.didgetaller.core.PitchFrame)->Unit
            // The transport is not used: deterministic PCM enters the production reading callback.
            // A capture UI fixture with no writer or AudioRecord: never claims physical recording.
            compose.runOnIdle {registerSyntheticCapture(mic)}
            val stream=PitchStream(profile,includeVisuals=false)
            val pcm=ShortArray(66150){i->(weights.mapIndexed {h,w->w*sin(2*PI*hz*(h+1)*i/44100)}.sum()/weights.sum()*12000).toInt().toShort()}
            val readings=pcm.asList().chunked(4096).mapNotNull {stream.appendFrame(it.toShortArray())}
            readings.forEach {r->compose.runOnIdle {callback(r)};android.os.SystemClock.sleep(profile.analysisChunks*93L)}
            compose.runOnIdle {assertTrue("$profile readings=${readings.size}, hz=${vm.reading.hz}, listening=${vm.listening}",vm.stableReading);assertEquals(hz,vm.filteredHz,1.0);assertEquals(profile,vm.instrument);assertEquals(readings.size,vm.sessionTimeline.size)}
            if(limited)capture("$name-before-accessibility-scroll")
            if(limited)compose.onNodeWithTag("measurement-note-name").performScrollTo()
            compose.onNodeWithTag("measurement-note-name").assertIsDisplayed().assertTextEquals(if(profile==InstrumentProfile.NATIVE_AMERICAN_FLUTE)"A4" else "C♯2")
            if(limited)compose.onNodeWithText(uiText(R.string.ui_stable_note)).performScrollTo()
            compose.onNodeWithText(uiText(R.string.ui_stable_note)).assertIsDisplayed()
            compose.onNodeWithText(hzLabel(vm.filteredHz)).assertIsDisplayed()
            if(limited)compose.onNodeWithTag("discard-recording").performScrollTo().assertIsDisplayed()
            val stableParts=listOf("measurement-note-slot","measurement-note-name","measurement-frequency","acoustic-signal-status").map {compose.onNodeWithTag(it).fetchSemanticsNode().boundsInRoot}
            val stableCard=compose.onNodeWithTag("measurement-card").fetchSemanticsNode().boundsInRoot
            val stableSave=compose.onNodeWithTag("recording-primary").fetchSemanticsNode().boundsInRoot
            val stableDiscard=compose.onNodeWithTag("discard-recording").fetchSemanticsNode().boundsInRoot
            assertTrue("Controls must follow the measurement card",stableSave.top>=stableCard.bottom)
            val navigation=compose.onNodeWithTag("main-navigation").fetchSemanticsNode().boundsInRoot
            assertTrue("Save must fit above navigation",stableSave.bottom<=navigation.top)
            assertTrue("Discard must fit above navigation",stableDiscard.bottom<=navigation.top)
            capture(name)
            compose.runOnIdle {vm.selectInstrument(if(profile==InstrumentProfile.DIDGERIDOO)InstrumentProfile.NATIVE_AMERICAN_FLUTE else InstrumentProfile.DIDGERIDOO);assertEquals(profile,vm.instrument)}
            compose.runOnIdle {callback(ar.didgetaller.core.PitchFrame(PitchDetector.Reading()));assertEquals(0.0,vm.filteredHz,0.0);assertFalse(vm.stableReading)}
            if(limited)compose.onNodeWithText(uiText(R.string.recording_waiting_stable)).performScrollTo()
            compose.onNodeWithText(uiText(R.string.recording_waiting_stable)).assertIsDisplayed()
            if(limited)compose.onNodeWithTag("discard-recording").performScrollTo()
            compose.onNodeWithTag("measurement-frequency").assertTextEquals("— Hz")
            assertEquals(stableCard,compose.onNodeWithTag("measurement-card").fetchSemanticsNode().boundsInRoot)
            assertEquals(stableSave,compose.onNodeWithTag("recording-primary").fetchSemanticsNode().boundsInRoot)
            assertEquals(stableDiscard,compose.onNodeWithTag("discard-recording").fetchSemanticsNode().boundsInRoot)
            capture("$name-silence")
            compose.runOnIdle {callback(ar.didgetaller.core.PitchFrame(PitchDetector.Reading(confidence=.52,rms=.10)));assertEquals(0.0,vm.filteredHz,0.0)}
            if(limited)compose.onNodeWithText(uiText(R.string.ui_signal_present_uncertain_frequency)).performScrollTo()
            compose.onNodeWithText(uiText(R.string.ui_signal_present_uncertain_frequency)).assertIsDisplayed()
            if(limited)compose.onNodeWithTag("discard-recording").performScrollTo()
            val nowParts=listOf("measurement-note-slot","measurement-note-name","measurement-frequency","acoustic-signal-status").map {compose.onNodeWithTag(it).fetchSemanticsNode().boundsInRoot}
            assertEquals("parts stable=$stableParts now=$nowParts",stableCard,compose.onNodeWithTag("measurement-card").fetchSemanticsNode().boundsInRoot)
            assertEquals(stableSave,compose.onNodeWithTag("recording-primary").fetchSemanticsNode().boundsInRoot)
            assertEquals(stableDiscard,compose.onNodeWithTag("discard-recording").fetchSemanticsNode().boundsInRoot)
            capture("$name-uncertain")
            compose.runOnIdle {endSyntheticCapture(mic);vm.microphoneStop()}
        }
        meter(InstrumentProfile.DIDGERIDOO,70.0,listOf(1.0,.4,.2),"measure-drone")
        meter(InstrumentProfile.NATIVE_AMERICAN_FLUTE,440.0,listOf(.15,1.0,.2),"measure-flute")
        meter(InstrumentProfile.DIDGERIDOO,70.0,listOf(.04,.1,1.0,.8,.5),"measure-harmonics")
        compose.runOnIdle {assertEquals(35,vm.minHz);assertEquals(140,vm.maxHz)}
    }

    @Suppress("UNCHECKED_CAST")
    @Test fun acousticUncertaintyDetailsDoNotBecomeNotesOrPersistedMeasurements(){
        val store=RecordingStore(app)
        val pcm=ShortArray(44100)
        val saved=store.save(WavCodec.encode(pcm,pcm.size,44100),emptyList(),1234L)
        val originalWav=store.file(saved.id).readBytes()
        val prefs=app.getSharedPreferences("local_data",Context.MODE_PRIVATE)
        val originalIndex=prefs.getString("recordings",null)
        show()
        val mic=TallerViewModel::class.java.getDeclaredField("mic").apply {isAccessible=true}.get(vm)
        val callback=MicrophoneEngine::class.java.getDeclaredField("onReading").apply {isAccessible=true}.get(mic) as (ar.didgetaller.core.PitchFrame)->Unit
        compose.runOnIdle {
            registerSyntheticCapture(mic as MicrophoneEngine)
        }
        fun deliver(samples:ShortArray) {
            val stream=PitchStream(InstrumentProfile.DIDGERIDOO,includeVisuals=false)
            val reading=samples.asList().chunked(4096).mapNotNull {stream.appendFrame(it.toShortArray())}.last()
            compose.runOnIdle {callback(reading)}
        }
        val random=java.util.Random(326)
        val noise=ShortArray(20480){(random.nextInt(12000)-6000).toShort()}
        deliver(noise)
        compose.onNodeWithText(uiText(R.string.ui_signal_present_uncertain_frequency)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("measurement-details").performScrollTo().performClick()
        compose.onNodeWithTag("acoustic-diagnostics-toggle").performScrollTo().performClick()
        compose.onNodeWithTag("acoustic-diagnostic-candidate").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("acoustic-diagnostic-values").assertExists()
        compose.onNodeWithTag("acoustic-diagnostic-reason").assertExists()
        compose.onNodeWithTag("acoustic-diagnostic-candidate").assertTextEquals(
            uiText(R.string.acoustic_diagnostics_candidate,vm.acousticSample!!.candidateHz!!))
        compose.onNodeWithTag("acoustic-diagnostic-reason").assertTextEquals(
            uiText(R.string.acoustic_diagnostics_reason,uiText(R.string.acoustic_reason_low_periodicity)))
        compose.runOnIdle {
            assertEquals(AcousticDiagnostics.Signal.UNCERTAIN_PITCH,vm.acousticSample!!.signal)
            assertNotNull(vm.acousticSample!!.candidateHz);assertEquals(0.0,vm.filteredHz,0.0)
            assertTrue(vm.sessionTimeline.all {it.hz==null})
            assertTrue(PitchTrace.build(vm.sessionTimeline,vm.instrument).isEmpty())
        }
        capture("uncertainty-details")
        deliver(ShortArray(20480){(12000*sin(2*PI*70*it/44100)).toInt().toShort()})
        compose.runOnIdle {
            assertEquals(AcousticDiagnostics.Signal.ACCEPTED_PITCH,vm.acousticSample!!.signal)
            assertEquals(70.0,vm.filteredHz,.1);assertEquals(70.0,vm.sessionTimeline.last().hz!!,.1)
        }
        deliver(ShortArray(20480))
        compose.onNodeWithText(uiText(R.string.ui_listening_no_signal)).performScrollTo().assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(AcousticDiagnostics.Signal.NO_RELEVANT_SIGNAL,vm.acousticSample!!.signal)
            assertNull(vm.acousticSample!!.candidateHz);assertNull(vm.sessionTimeline.last().hz)
        }
        deliver(noise)
        compose.runOnIdle {
            endSyntheticCapture(mic as MicrophoneEngine)
            vm.microphoneStop()
            assertEquals(4,vm.recentAcousticDiagnostics.size)
            assertNotNull(vm.acousticSample)
        }
        compose.onNodeWithTag("acoustic-diagnostic-candidate").performScrollTo().assertIsDisplayed()
        compose.runOnIdle {
            vm.selectInstrument(InstrumentProfile.NATIVE_AMERICAN_FLUTE)
            assertNull(vm.acousticSample);assertTrue(vm.recentAcousticDiagnostics.isEmpty())
        }
        compose.onNodeWithTag("acoustic-diagnostics-toggle").assertDoesNotExist()
        assertEquals(originalIndex,prefs.getString("recordings",null))
        assertArrayEquals(originalWav,store.file(saved.id).readBytes())
    }

    @Test fun historicalAndLatestTimelinesRetainDurationOriginalsAndUsefulCurves(){
        inspectTimelines("v325-real-fixtures.json","real")
    }

    @Test fun privateWavDetectorTimelinesPreserveOriginalsAndTimeExtent(){
        inspectTimelines("v326-real-fixtures.json","wav-output")
    }

    private fun inspectTimelines(name:String,prefix:String){
        ar.didgetaller.requirePrivateFixtures()
        val source=File(compose.activity.getExternalFilesDir(null),name)
        assumeTrue("Fixture privado local requerido",source.isFile)
        val raw=JSONArray(source.readText());val store=RecordingStore(app)
        val items=(0 until raw.length()).map {i->
            val s=raw.getJSONObject(i);val a=s.getJSONArray("timeline")
            val points=(0 until a.length()).map {j->val p=a.getJSONArray(j);SessionAnalysis.Point(p.getLong(0),if(p.isNull(1))null else p.getDouble(1),p.getDouble(2))}
            val frames=(s.getLong("durationMs")*44100/1000).toInt()
            s.getString("label") to store.save(WavCodec.encode(ShortArray(frames),frames,44100),points,s.getLong("createdAt"))
        }
        show();library();capture("$prefix-library")
        for((label,item) in items){
            open(item);capture("$prefix-$label-detail")
            val area=compose.onNodeWithTag("time-chart").fetchSemanticsNode().config[PlotWindow]
            assertEquals(item.durationMs.toDouble(),area.x.high,1.0)
            compose.onNodeWithTag("expand-plot").performScrollTo().performClick();capture("$prefix-$label-fullscreen")
            val trace=PitchTrace.build(item.timeline,item.instrument)
            if(InstrumentationRegistry.getArguments().getString("baseline")!="true")
                assertTrue(trace.count {!it.uncertain}>=item.timeline.count {it.hz!=null}*.70)
            assertEquals(item.timeline,store.list().first {it.id==item.id}.timeline)
            back();back()
        }
    }
    private class IsolatedApp(context:Context):Application(){
        init {attachBaseContext(context)}
        override fun getFilesDir()=File(baseContext.filesDir,"recovery-tests").apply {mkdirs()}
        override fun getSharedPreferences(name:String,mode:Int):SharedPreferences=baseContext.getSharedPreferences("recovery-tests-$name",mode)
        fun clean(){listOf("local_data","session_tools").forEach {getSharedPreferences(it,MODE_PRIVATE).edit().clear().commit()};filesDir.deleteRecursively()}
    }
}
