package com.pureframe.exif.ui.screens

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.setMain
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext

/**
 * Stand-in for Android's main thread. Like Dispatchers.Main.immediate, code that is
 * already on the thread runs straight away. It is never reset, because a ViewModel's
 * last coroutines can still be finishing when its test ends.
 *
 * An exception no coroutine caught would crash the app, so it is kept for [waitUntil].
 */
@OptIn(ExperimentalCoroutinesApi::class)
private object MainThread : CoroutineDispatcher() {
    @Volatile private var thread: Thread? = null
    val crash = AtomicReference<Throwable?>()
    val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "test-main").apply { isDaemon = true }.also { thread = it }
    }

    init {
        Dispatchers.setMain(this)
        Thread.setDefaultUncaughtExceptionHandler { _, e -> crash.compareAndSet(null, e) }
    }

    override fun isDispatchNeeded(context: CoroutineContext) = Thread.currentThread() !== thread
    override fun dispatch(context: CoroutineContext, block: Runnable) = executor.execute(block)
}

/** Runs [block] on the main thread, the way the screens call their ViewModels. */
internal fun <T> onMain(block: () -> T): T = MainThread.executor.submit(Callable(block)).get()

/** Waits for work a ViewModel does on other threads, and fails if any of it crashed. */
internal fun waitUntil(what: String, condition: () -> Boolean) {
    val end = System.nanoTime() + 5_000_000_000
    while (true) {
        val done = condition()
        MainThread.crash.getAndSet(null)?.let { throw AssertionError("The app would have crashed", it) }
        if (done) return
        if (System.nanoTime() > end) throw AssertionError("Timed out waiting for $what")
        Thread.sleep(2)
    }
}
