package com.droiddeck.launcher.runtime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuestWorkersPlacementTest {
    private fun cgroup(cpuset: String, cpu: String, controller: String = "cpu") =
        "4:memory:/\n3:cpuset:$cpuset\n2:$controller:$cpu\n1:blkio:/\n0::/uid_10114/pid_14908\n"

    @Test
    fun onlyTheTopAppsCoresWithTheForegroundsShareAreMisplaced() {
        assertTrue(GuestWorker.misplaced(cgroup("/top-app", "/foreground")))
        assertTrue(GuestWorker.misplaced(cgroup("/top-app", "/foreground", "cpu,cpuacct")))
        assertTrue(GuestWorker.misplaced(cgroup("/top-app", "/foreground", "schedtune")))
        assertFalse(GuestWorker.misplaced(cgroup("/top-app", "/top-app")))
        assertFalse(GuestWorker.misplaced(cgroup("/top-app", "/")))
    }

    @Test
    fun anAppInTheBackgroundOrAnotherLayoutIsLeftAlone() {
        assertFalse(GuestWorker.misplaced(cgroup("/foreground", "/foreground")))
        assertFalse(GuestWorker.misplaced(cgroup("/background", "/background")))
        assertFalse(GuestWorker.misplaced("0::/uid_10114/pid_14908\n"))
        assertFalse(GuestWorker.misplaced(""))
    }
}
