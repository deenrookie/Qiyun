package cn.qiyun.home;

import android.app.Instrumentation;
import android.content.*;
import android.os.*;
import android.view.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

// Emulator-only instrumentation. The fixture album must be the entire test library.
final class TimelineProbe {
    final Instrumentation runner;
    Main m;
    final List<Long> frames = Collections.synchronizedList(new ArrayList<>());
    final List<Long> callbacks = Collections.synchronizedList(new ArrayList<>());
    final List<Long> events = new ArrayList<>();
    final AtomicLong draw = new AtomicLong();
    boolean sampling;
    long prev;
    TimelineProbe(Instrumentation r) { runner = r; }
    static long now() { return SystemClock.elapsedRealtimeNanos(); }
    static long ms(long ns) { return ns / 1000000; }
    void report(String message) {
        Bundle b = new Bundle();
        b.putString("perf", message);
        runner.sendStatus(1, b);
    }
    void waitFor(BooleanSupplier condition, String what) {
        long until = now() + 45000000000L;
        boolean[] yes = {false};
        while (now() < until) {
            runner.runOnMainSync(() -> yes[0] = condition.getAsBoolean());
            if (yes[0]) return;
            SystemClock.sleep(50);
        }
        throw new AssertionError(what);
    }
    void frame(long time) {
        if (!sampling) return;
        long n = now();
        if (prev != 0) callbacks.add(n - prev);
        prev = n;
        Choreographer.getInstance().postFrameCallback(this::frame);
    }
    void sampleInput() {
        long t = now();
        runner.runOnMainSync(() -> events.add(now() - t));
    }
    void summarize(String name, List<Long> data) {
        List<Long> a = new ArrayList<>(data);
        if (a.isEmpty()) throw new AssertionError("no " + name);
        Collections.sort(a);
        int slow=0, verySlow=0;
        for(long n:a) { if(n>50000000L)slow++; if(n>100000000L)verySlow++; }
        report(name+" count="+a.size()+" medianMs="+ms(a.get(a.size()/2))+" p95Ms="+ms(a.get(a.size()*95/100))
              +" maxMs="+ms(a.get(a.size()-1))+" over50="+slow+" over100="+verySlow);
    }
    void switchTo(int tab) {
        long t=now();
        runner.runOnMainSync(()->m.dock.getChildAt(tab).performClick());
        waitFor(()->m.tab==tab && m.root.isShown(), "tab "+tab);
        report("tab="+tab+" dispatchMs="+ms(now()-t));
    }
    void run(boolean preview) throws Exception {
        Context c=runner.getTargetContext();
        BackupQueue q=BackupQueue.get(c);
        m=(Main)runner.startActivitySync(new Intent(c,Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        waitFor(()->m.gallery!=null && m.top!=null, "login");
        runner.runOnMainSync(()->{m.gallery.device.selected=true; m.open(0);});
        waitFor(()->m.albumBackup!=null && m.albumBackup.isShown() && m.albumCount==9000, "9000 timeline");
        SystemClock.sleep(1700);
        if (preview) {
            report("preview ready");
            SystemClock.sleep(16000);
            runner.runOnMainSync(() -> m.albumBackup.performClick());
            waitFor(() -> {
                BackupPlan plan = Backup.preparation;
                return plan != null && plan.saved >= 128;
            }, "preview preparation");
            report("preview preparing");
            SystemClock.sleep(300);
            runner.runOnMainSync(() -> m.transfer.action.performClick());
            waitFor(() -> !Backup.active.get(), "preview rollback");
            if (q.count() != 0) throw new AssertionError("partial queue survived cancellation");
            runner.runOnMainSync(() -> m.gallery.device.select("QY9000", "IMG_0000"));
            waitFor(() -> m.albumBackup != null && m.albumBackup.isShown() && m.albumCount == 10,
                "scope of filtered backup");
            if (m.gallery.localIndex.backupPlan().count != 10) throw new AssertionError("filter lost");
            report("filter scope OK");
            runner.runOnMainSync(() -> m.finish());
            return;
        }
        runner.runOnMainSync(()->{
            m.albumBackup.performClick();
            if (!m.transfer.card.isShown()) throw new AssertionError("missing immediate feedback");
            m.transfer.action.performClick();
        });
        waitFor(()->!Backup.active.get(),"cancel");
        if(q.count()!=0)throw new AssertionError("cancel committed rows");
        report("cancel OK");
        runner.runOnMainSync(()->m.albumBackup.performClick());
        waitFor(() -> {
            BackupPlan plan = Backup.preparation;
            return plan != null && plan.saved >= 128;
        }, "cancel during insert");
        runner.runOnMainSync(()->m.transfer.action.performClick());
        waitFor(()->!Backup.active.get(), "rollback");
        if(q.count()!=0)throw new AssertionError("partial queue survived cancellation");
        report("partial insert rollback OK");
        SystemClock.sleep(600);
        HandlerThread thread=new HandlerThread("frame-metrics");
        thread.start();
        Window.OnFrameMetricsAvailableListener listener=(window,metric,dropped)->{
            long duration=metric.getMetric(FrameMetrics.TOTAL_DURATION);
            if(duration>0)frames.add(duration);
        };
        long[] start={0},click={0};
        runner.runOnMainSync(()->{
            m.getWindow().addOnFrameMetricsAvailableListener(listener,new Handler(thread.getLooper()));
            sampling=true;
            Choreographer.getInstance().postFrameCallback(this::frame);
            start[0]=now();
            m.albumBackup.performClick();
            click[0]=now()-start[0];
            m.transfer.card.getViewTreeObserver().addOnDrawListener(()->draw.compareAndSet(0,now()));
        });
        waitFor(()->draw.get()!=0,"first draw");
        report("clickMs="+ms(click[0])+" firstDrawMs="+ms(draw.get()-start[0]));
        long preparation=0, last=0;
        int step=0;
        boolean captured=false;
        while(Backup.active.get()) {
            long elapsed=ms(now()-start[0]);
            if(elapsed>1100000)throw new AssertionError("upload timeout");
            Backup worker=Backup.current;
            if(Backup.preparation==null && preparation==0) { preparation=elapsed; report("preparedMs="+elapsed); }
            if(elapsed-last>5000) {
                report("elapsedMs="+elapsed+" done="+(worker==null?-1:worker.processed)+" remaining="+q.count());
                last=elapsed;
            }
            if(step==0 && elapsed>1500){switchTo(2);step++;}
            else if(step==1 && elapsed>3200){switchTo(1);step++;}
            else if(step==2 && elapsed>5000){switchTo(0);step++;}
            else if(step>=3 && step<13 && elapsed>7000+(step-3)*450) {
                runner.runOnMainSync(()->m.scroll.smoothScrollBy(0,m.dp(145)));
                step++;
            }
            if (!captured && elapsed>14000) {
                captured=true;
                summarize("interactionRender",frames);
                summarize("interactionGap",callbacks);
                summarize("interactionDispatch",events);
            }
            sampleInput();
            SystemClock.sleep(80);
        }
        runner.runOnMainSync(()->{
            sampling=false;
            m.getWindow().removeOnFrameMetricsAvailableListener(listener);
        });
        thread.quitSafely();
        report("finishedMs="+ms(now()-start[0])+" remaining="+q.count()+" interactions="+step);
        summarize("render",frames);
        summarize("frameGap",callbacks);
        summarize("mainDispatch",events);
        if(q.count()!=0 || step!=13)throw new AssertionError(q.sample()+" "+m.pref("result"));
        runner.runOnMainSync(()->m.finish());
    }
}
