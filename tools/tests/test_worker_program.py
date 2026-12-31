import array
import os
import pathlib
import shutil
import socket
import struct
import subprocess
import tempfile
import unittest

SOURCE = pathlib.Path(__file__).resolve().parents[2] / "app/src/main/cpp/worker/ddworker.c"


@unittest.skipUnless(hasattr(socket, "SCM_RIGHTS") and (os.environ.get("CC") or shutil.which("cc")), "needs Linux and a C compiler")
class WorkerProgramTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(cls.tmp.cleanup)
        cls.program = pathlib.Path(cls.tmp.name) / "ddworker"
        subprocess.run([os.environ.get("CC", "cc"), "-O2", "-Wall", "-Wextra", "-Werror", "-o", str(cls.program), str(SOURCE)], check=True)

    def wait_for_launch(self, kept=()):
        app, worker = socket.socketpair()
        self.addCleanup(app.close)
        app.settimeout(20)
        process = subprocess.Popen([str(self.program), str(worker.fileno())], pass_fds=[worker.fileno(), *kept],
                                   stdout=subprocess.DEVNULL)
        self.addCleanup(process.wait)
        self.addCleanup(process.kill)
        worker.close()
        return app, process

    def send(self, app, argv, env=(), folder="", fds=(), nice=0, affinity=b""):
        """[fds]: pairs of an open fd here and its number in the program."""
        body = struct.pack("%di" % len(fds), *(target for _, target in fds)) + affinity
        body += b"".join(s.encode() + b"\0" for s in (folder, *argv, *env))
        data = struct.pack("5Ii", len(body), len(fds), len(affinity), len(argv), len(env), nice) + body
        numbers = [fd for fd, _ in fds]
        while numbers:
            now, numbers = numbers[:253], numbers[253:]
            app.sendmsg([data[:1]], [(socket.SOL_SOCKET, socket.SCM_RIGHTS, array.array("i", now))])
            data = data[1:]
        app.sendall(data)

    def run_program(self, script, targets=(1,), **launch):
        read, write = os.pipe()
        app, process = self.wait_for_launch()
        self.send(app, ["/bin/sh", "-c", script], fds=[(write, t) for t in targets], **launch)
        os.close(write)
        self.assertEqual(b"\1", app.recv(1))
        app.sendall(b"\1")
        with os.fdopen(read) as out:
            text = out.read()
        self.assertEqual(0, process.wait(20))
        return text.split(), process

    def test_the_program_gets_its_folder_variables_priority_and_a_session_of_its_own(self):
        out, process = self.run_program('echo $$ "$PWD" "$KEY" $(cut -d" " -f6,19 /proc/$$/stat) ${HOME-unset}',
                                        env=["KEY=a=b"], folder="/usr", nice=5)
        self.assertEqual([str(process.pid), "/usr", "a=b", str(process.pid), "5", "unset"], out)

    def test_every_fd_is_at_its_number_and_no_other_is_left_open(self):
        # 3 is likely the number of the socket, or of an fd as it arrives; 1300 is above where they are moved to
        out, _ = self.run_program('for f in /proc/$$/fd/*; do [ -e $f ] && echo ${f##*/}; done; true', targets=(1, 3, 4, 5, 1300))
        self.assertEqual({"0", "1", "2", "3", "4", "5", "1300"}, set(out))

    def test_more_fds_than_one_message_carries(self):
        targets = (1, *range(10, 310))
        out, _ = self.run_program('ls /proc/$$/fd | wc -l', targets=targets)
        self.assertEqual([str(len(targets) + 2)], out)

    def test_a_number_the_binder_fd_holds_moves_the_binder_fd(self):
        zero = os.open("/dev/zero", os.O_RDONLY)
        os.dup2(zero, 900)
        os.close(zero)
        self.addCleanup(os.close, 900)
        read, write = os.pipe()
        app, process = self.wait_for_launch(kept=[900])
        self.send(app, ["/bin/sh", "-c", 'readlink /proc/$$/fd/900; ls -l /proc/$$/fd | grep -c /dev/zero'], fds=[(write, 1), (write, 900)])
        os.close(write)
        self.assertEqual(b"\1", app.recv(1))
        app.sendall(b"\1")
        with os.fdopen(read) as out:
            place, copies = out.read().split()
        self.assertTrue(place.startswith("pipe:"), place)
        self.assertEqual("1", copies)
        self.assertEqual(0, process.wait(20))

    def test_nothing_runs_without_the_last_word(self):
        with tempfile.TemporaryDirectory() as tmp:
            for leave in "before", "sent", "answered":
                app, process = self.wait_for_launch()
                if leave != "before":
                    self.send(app, ["/bin/sh", "-c", "touch %s/ran" % tmp])
                if leave == "answered":
                    self.assertEqual(b"\1", app.recv(1))
                app.close()
                self.assertEqual(127, process.wait(20), leave)
            self.assertEqual([], os.listdir(tmp))

    def test_a_launch_that_does_not_add_up_is_refused(self):
        for header, body in ((5, 0, 0, 1, 0, 0), b"/bin/"), ((8, 0, 0, 2, 0, 0), b"\0/bin/s\0"), ((4, 3, 0, 0, 0, 0), b"\0\0\0\0"), ((1 << 30, 0, 0, 1, 0, 0), b""):
            app, process = self.wait_for_launch()
            app.sendall(struct.pack("5Ii", *header) + body)
            self.assertEqual(127, process.wait(20), header)


if __name__ == "__main__":
    unittest.main()
