package com.padnote.android;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.ViewMatchers.isNotChecked;
import static androidx.test.espresso.matcher.RootMatchers.isDialog;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.hamcrest.Matchers.allOf;
import static org.junit.Assert.*;

import android.content.Context;
import android.os.SystemClock;
import android.view.MotionEvent;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

@RunWith(AndroidJUnit4.class)
public final class DshSelectionHandoffInstrumentedTest {
    @Test public void lassoCanSendSelectionToPairedDshWithoutAnyTabletAiProfile() throws Exception {
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        String originalAi= new AiConfigStore(context).activeProfileId();
        new AiConfigStore(context).setActiveProfileId("");
        String marker=UUID.randomUUID().toString();
        NoteStore.Entry note=NoteStore.create(context,"DSH selection UI "+marker);
        AgentConnectionStore connections=new AgentConnectionStore(context);
        AgentConnectionStore.Config paired=connections.addBridge("DSH fixture",
                AgentConnectionStore.Kind.DSH,"https://bridge.test","bridge-"+marker,
                "dsh-"+marker,"fixture-token");
        Map<String,Boolean> features=new LinkedHashMap<>();
        features.put("run_submission",true);features.put("run_status",true);
        features.put("task_bundle",true);features.put("selection_image_bundle",true);
        features.put("delivery_contract_v1",true);features.put("artifacts",true);
        assertTrue(connections.applyProbeSuccess(paired.id,paired.revision,
                new AgentConnectionClient.ProbeResult("verified",paired.bridgeId,paired.instanceId,features)));
        AgentConnectionStore.Config target=connections.get(paired.id);
        File tasksRoot=new File(context.getCacheDir(),"dsh-ui-task-"+marker);
        AgentTaskStore tasks=new AgentTaskStore(tasksRoot);
        AtomicReference<AgentHttpTransport.Request> submitted=new AtomicReference<>();
        CountDownLatch postFinished=new CountDownLatch(1);
        AtomicReference<Throwable> transportFailure=new AtomicReference<>();
        ActivityScenario<MainActivity> scenario=null;
        try {
            scenario=ActivityScenario.launch(MainActivity.class);
            ActivityScenario<MainActivity> editor=scenario;
            clickNoteWhenVisible(note.title);
            waitFor(()->{
                AtomicReference<Boolean> ready=new AtomicReference<>(false);
                editor.onActivity(activity->ready.set(activity.editorReadyForImageTest(note.id)));
                return ready.get();
            },"editor did not become ready");
            editor.onActivity(activity->{
                assertNull("DSH selection must not require a tablet model profile",
                        new AiConfigStore(context).activeProfile());
                activity.setAgentTaskStoreForTest(tasks);
                activity.setVideoTaskClientFactoryForTest(()->new AgentTaskClient(request->{
                    try {
                        if("POST".equals(request.method)) {
                            submitted.set(request);
                            return response(request,202,"{\"task_id\":\"remote-"+marker+
                                    "\",\"instance_id\":\"dsh-"+marker+"\",\"status\":\"queued\"}");
                        }
                        return response(request,200,"{\"task_id\":\"remote-"+marker+
                                "\",\"instance_id\":\"dsh-"+marker+
                                "\",\"status\":\"queued\",\"output\":\"\",\"error\":\"\",\"artifacts\":[],"+
                                "\"parent_task_id\":\"\",\"conversation_id\":\"\",\"followup_available\":false,"+
                                "\"followup_reason\":\"\",\"delivery\":{\"status\":\"pending\",\"expected\":[\"image\"],"+
                                "\"missing\":[\"image\"],\"artifact_count\":0}}");
                    } catch(Throwable failure) {
                        transportFailure.set(failure);postFinished.countDown();throw failure;
                    } finally {
                        if("POST".equals(request.method))postFinished.countDown();
                    }
                }));
                selectFixtureStroke(activity.canvasForTest());
            });

            onView(allOf(withText(R.string.dsh_selection_action),isDisplayed())).perform(click());
            waitFor(()->{
                try {
                    onView(withText(R.string.dsh_selection_compose_title)).inRoot(isDialog())
                            .check(matches(isDisplayed()));
                    return true;
                } catch (RuntimeException | AssertionError pending) { return false; }
            },"selection composer did not open after crop rendering");
            onView(withText(R.string.dsh_selection_choose_agent)).inRoot(isDialog()).perform(click());
            // A single paired target goes straight to an explicit send confirmation.
            onView(withText(R.string.dsh_selection_confirm_title)).inRoot(isDialog())
                    .check(matches(isDisplayed()));
            onView(withText(R.string.dsh_selection_return_image)).inRoot(isDialog())
                    .check(matches(isNotChecked()));
            onView(withText(R.string.dsh_selection_return_image)).inRoot(isDialog()).perform(click());
            onView(withText(R.string.dsh_selection_send)).inRoot(isDialog()).perform(click());
            assertTrue("PadNote did not submit the crop",postFinished.await(20,TimeUnit.SECONDS));
            if(transportFailure.get()!=null)throw new AssertionError("fake Bridge request failed",transportFailure.get());
            AgentHttpTransport.Request request=submitted.get();assertNotNull(request);
            JSONObject body=new JSONObject(new String(request.body,StandardCharsets.UTF_8));
            assertEquals("selection_image_bundle",body.getString("required_capability"));
            assertEquals("image",body.getJSONArray("expected_outputs").getString(0));
            assertEquals(note.id,body.getJSONObject("source").getString("note_id"));
            byte[] zipBytes=android.util.Base64.decode(body.getString("bundle_base64"),android.util.Base64.DEFAULT);
            boolean foundSelection=false,foundPaper=false,foundNoteText=false;
            byte[] selectionPng=null;int contentBytes=-1;
            try(ZipInputStream zip=new ZipInputStream(new java.io.ByteArrayInputStream(zipBytes))){
                for(ZipEntry entry;(entry=zip.getNextEntry())!=null;){
                    java.io.ByteArrayOutputStream data=new java.io.ByteArrayOutputStream();
                    byte[] buffer=new byte[1024];int count;
                    while((count=zip.read(buffer))!=-1)data.write(buffer,0,count);
                    if("input/selection.png".equals(entry.getName())){
                        foundSelection=true;selectionPng=data.toByteArray();
                    }
                    foundPaper|="input/paper.pdf".equals(entry.getName());
                    if("input/content.md".equals(entry.getName())){
                        foundNoteText=true;contentBytes=data.size();
                    }
                }
            }
            assertTrue("frozen selection PNG missing",foundSelection);
            assertNotNull(selectionPng);assertTrue(selectionPng.length>8);
            assertEquals((byte)0x89,selectionPng[0]);
            assertFalse("whole-page PDF leaked into the DSH task",foundPaper);
            assertTrue("task schema's empty content placeholder is present",foundNoteText);
            assertEquals("no note-wide text is bundled",0,contentBytes);
            waitFor(()->{
                for(AgentTaskStore.Task task:tasks.list())
                    if(note.id.equals(task.noteId)&&task.status==AgentTaskStore.Status.QUEUED)return true;
                return false;
            },"queued DSH task was not persisted");
            AgentTaskStore.Task saved=tasks.list().get(0);
            assertEquals(note.id,saved.noteId);
            assertEquals(AgentTaskStore.Status.QUEUED,saved.status);
        } finally {
            if(scenario!=null)scenario.close();
            connections.delete(paired.id);
            new AiConfigStore(context).setActiveProfileId(originalAi==null?"":originalAi);
            deleteTree(tasksRoot);
            try{NoteStore.delete(context,note.id);}catch(Exception ignored){}
        }
    }

    private static void clickNoteWhenVisible(String title)throws Exception{
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(20);
        while(System.nanoTime()<deadline){
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            try{onView(withText(title)).perform(click());return;}
            catch(RuntimeException|AssertionError pending){Thread.sleep(50L);}
        }
        fail("fixture note did not become visible on the bookshelf");
    }

    private static AgentHttpTransport.Response response(AgentHttpTransport.Request request,
                                                         int status,String json)throws Exception{
        return new AgentHttpTransport.Response(status,request.url,request.url,
                json.getBytes(StandardCharsets.UTF_8),java.util.Collections.emptyMap());
    }

    private interface Condition{boolean test()throws Exception;}
    private static void waitFor(Condition condition,String message)throws Exception{
        long deadline=SystemClock.uptimeMillis()+12000L;
        while(SystemClock.uptimeMillis()<deadline){if(condition.test())return;SystemClock.sleep(50);}
        fail(message);
    }

    private static void selectFixtureStroke(NoteCanvasView canvas){
        canvas.setPenOnly(false);canvas.setTool(NoteCanvasView.Tool.PEN);
        drawStroke(canvas,200,200,260,240);
        canvas.setTool(NoteCanvasView.Tool.LASSO);
        long time=SystemClock.uptimeMillis();
        dispatchWorld(canvas,time,time,MotionEvent.ACTION_DOWN,150,150);
        dispatchWorld(canvas,time,time+8,MotionEvent.ACTION_MOVE,320,150);
        dispatchWorld(canvas,time,time+16,MotionEvent.ACTION_MOVE,320,300);
        dispatchWorld(canvas,time,time+24,MotionEvent.ACTION_MOVE,150,300);
        dispatchWorld(canvas,time,time+32,MotionEvent.ACTION_UP,150,150);
        assertEquals(1,canvas.getSelectionCount());
    }
    private static void drawStroke(NoteCanvasView canvas,float x1,float y1,float x2,float y2){
        long time=SystemClock.uptimeMillis();
        dispatchWorld(canvas,time,time,MotionEvent.ACTION_DOWN,x1,y1);
        dispatchWorld(canvas,time,time+8,MotionEvent.ACTION_MOVE,x2,y2);
        dispatchWorld(canvas,time,time+16,MotionEvent.ACTION_UP,x2,y2);
    }
    private static void dispatchWorld(NoteCanvasView canvas,long down,long event,int action,float x,float y){
        MotionEvent motion=MotionEvent.obtain(down,event,action,
                x*canvas.getViewportScale()+canvas.getViewportPanX(),
                y*canvas.getViewportScale()+canvas.getViewportPanY(),0);
        canvas.onTouchEvent(motion);motion.recycle();
    }
    private static void deleteTree(File file){
        if(file==null||!file.exists())return;
        File[] children=file.listFiles();if(children!=null)for(File child:children)deleteTree(child);
        file.delete();
    }
}
