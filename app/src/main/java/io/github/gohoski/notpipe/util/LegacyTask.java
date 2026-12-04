package io.github.gohoski.notpipe.util;

import android.os.Handler;
import android.os.Looper;
import android.os.Process;

import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import io.github.gohoski.notpipe.NotPipe;

/** Runs one background operation and delivers its callbacks on the main thread. */
public abstract class LegacyTask<Params, Progress, Result> {
    public enum Status {
        PENDING, RUNNING, FINISHED
    }

    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());
    private static final Executor EXECUTOR = NotPipe.SDK >= 4 && NotPipe.SDK < 11
            ? new ThreadPoolExecutor(5, 128, 1L, TimeUnit.SECONDS, new LinkedBlockingQueue<Runnable>(10))
            : Executors.newSingleThreadExecutor();

    private volatile Status status = Status.PENDING;
    private volatile boolean cancelled;
    private FutureTask<Result> future;

    /** @return the current task status */
    public final Status getStatus() {
        return status;
    }

    /** @return whether cancellation was requested */
    public final boolean isCancelled() {
        return cancelled;
    }

    /**
     * @param mayInterruptIfRunning whether to interrupt the background thread
     * @return whether this call cancelled the task before its result callback began
     */
    public final synchronized boolean cancel(boolean mayInterruptIfRunning) {
        if (future == null || cancelled) return false;
        cancelled = true;
        future.cancel(mayInterruptIfRunning);
        return true;
    }

    /**
     * Starts the task once, from the main thread.
     * @param params arguments for the background operation
     * @return this task
     */
    public final LegacyTask<Params, Progress, Result> execute(final Params... params) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            throw new IllegalStateException("LegacyTask must be started on the main thread");
        }
        if (status != Status.PENDING) {
            throw new IllegalStateException("LegacyTask can only be executed once");
        }

        FutureTask<Result> work = new FutureTask<Result>(new Callable<Result>() {
            public Result call() {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                return isCancelled() ? null : doInBackground(params);
            }
        }) {
            @Override
            protected void done() {
                try {
                    postResult(get(), null);
                } catch (CancellationException e) {
                    postResult(null, null);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    postResult(null, e);
                } catch (ExecutionException e) {
                    postResult(null, e.getCause());
                }
            }
        };

        synchronized (this) {
            future = work;
            status = Status.RUNNING;
        }
        onPreExecute();
        EXECUTOR.execute(work);
        return this;
    }

    protected abstract Result doInBackground(Params... params);

    protected void onPreExecute() {
    }

    protected void onPostExecute(Result result) {
    }

    protected void onProgressUpdate(Progress... values) {
    }

    protected void onCancelled() {
    }

    protected final void publishProgress(final Progress... values) {
        if (cancelled) return;
        MAIN_HANDLER.post(new Runnable() {
            public void run() {
                if (!cancelled && status == Status.RUNNING) {
                    onProgressUpdate(values);
                }
            }
        });
    }

    private void postResult(final Result result, final Throwable error) {
        MAIN_HANDLER.post(new Runnable() {
            public void run() {
                synchronized (LegacyTask.this) {
                    future = null;
                }
                try {
                    if (cancelled) {
                        onCancelled();
                    } else if (error != null) {
                        throw new RuntimeException("LegacyTask failed in doInBackground", error);
                    } else {
                        onPostExecute(result);
                    }
                } finally {
                    status = Status.FINISHED;
                }
            }
        });
    }
}
