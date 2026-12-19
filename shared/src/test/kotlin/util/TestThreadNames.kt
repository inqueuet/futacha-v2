package com.valoser.futacha.shared.util

/**
 * The name of the thread running now, as it was given: the coroutine debug agent of the tests adds " @coroutine#n" while a
 * coroutine runs on it, so a name read raw never equals the name the test gave its caller's thread, and a check that
 * "none ran on the caller's thread" passed with every call on it. Tests read a thread's name only here
 * (TestThreadNameArchitectureTest).
 */
internal fun currentThreadName(): String = Thread.currentThread().name.substringBefore(" @coroutine#")
