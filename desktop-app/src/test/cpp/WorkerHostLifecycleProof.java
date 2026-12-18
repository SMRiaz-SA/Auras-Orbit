import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Standalone actual launcher proof; only exact fixture processes are observed or terminated. */
public final class WorkerHostLifecycleProof {
    static String java() { return Path.of(System.getProperty("java.home"), "bin", "java.exe").toString(); }
    static List<String> javaCommand(String... args) {
        var c = new ArrayList<>(List.of(java(), "-cp", System.getProperty("java.class.path"), WorkerHostLifecycleProof.class.getName()));
        c.addAll(List.of(args)); return c;
    }
    static List<String> wrap(Path launcher, List<String> command) {
        var parent = ProcessHandle.current();
        var c = new ArrayList<>(List.of(launcher.toString(), Long.toString(parent.pid()),
                Long.toString(parent.info().startInstant().orElseThrow().toEpochMilli()), "--hex"));
        for(String arg:command)c.add("h"+HexFormat.of().formatHex(arg.getBytes(StandardCharsets.UTF_8)));
        return c;
    }
    static void identity(Path file, ProcessHandle process) throws IOException {
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(temporary, process.pid() + "\n" + process.info().startInstant().orElseThrow());
        Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE);
    }
    static ProcessHandle readIdentity(Path file) throws Exception {
        for (int n=0; n<200 && !Files.isRegularFile(file); n++) Thread.sleep(50);
        var lines = Files.readAllLines(file);
        var process = ProcessHandle.of(Long.parseLong(lines.get(0))).orElseThrow();
        if (!process.info().startInstant().orElseThrow().equals(Instant.parse(lines.get(1))))
            throw new AssertionError("Fixture process identity changed");
        return process;
    }
    static void assertExit(ProcessHandle p) throws Exception {
        if (p.isAlive()) p.onExit().get(15, TimeUnit.SECONDS);
        if (p.isAlive()) throw new AssertionError("Owned process survived supervisor termination");
    }
    public static void main(String[] args) throws Exception {
        if (args.length>0 && args[0].equals("--environment")) {
            if (System.getenv("ORBIT_TEST_PARENT_SECRET") != null)
                throw new AssertionError("Parent secret inherited by worker");
            if (System.getenv("JAVA_TOOL_OPTIONS") != null)
                throw new AssertionError("Parent JVM options inherited by worker");
            if (System.getenv("SystemRoot") == null || System.getenv("TEMP") == null)
                throw new AssertionError("Required Windows environment missing");
            if (System.getProperty("orbit.test.injected") != null)
                throw new AssertionError("Parent JVM options changed worker JVM");
            System.out.println("WORKER_ENVIRONMENT_PROOF_PASSED");
            return;
        }
        if (args.length>0 && args[0].equals("--echo")) {
            for (int i=1;i<args.length;i++)
                System.out.println(Base64.getEncoder().encodeToString(args[i].getBytes(StandardCharsets.UTF_8)));
            System.err.println("STDERR_FIXTURE"); System.exit(17);
        }
        if (args.length>0 && args[0].equals("--descendant")) {
            identity(Path.of(args[1]), ProcessHandle.current());
            Thread.sleep(120000); return;
        }
        if (args.length>0 && args[0].equals("--worker")) {
            Path dir=Path.of(args[1]);
            identity(dir.resolve("worker.pid"), ProcessHandle.current());
            new ProcessBuilder(javaCommand("--descendant",dir.resolve("descendant.pid").toString())).start();
            Thread.sleep(120000); return;
        }
        if (args.length>0 && args[0].equals("--supervisor")) {
            Path dir=Path.of(args[2]);
            Process child=new ProcessBuilder(wrap(Path.of(args[1]),javaCommand("--worker",dir.toString()))).start();
            identity(dir.resolve("launcher.pid"),child.toHandle());
            Thread.sleep(120000); return;
        }
        if (args.length!=1) throw new IllegalArgumentException("Launcher path required");
        Path launcher=Path.of(args[0]).toAbsolutePath();
        String[] values={"space separated", "literal \"quote\"", "trailing\\", "", "unicode-\u03bb"};
        var command=new ArrayList<>(List.of("--echo"));command.addAll(List.of(values));
        Process echo=new ProcessBuilder(wrap(launcher,javaCommand(command.toArray(String[]::new)))).start();
        if(!echo.waitFor(15,TimeUnit.SECONDS)||echo.exitValue()!=17)throw new AssertionError("Exit code propagation failed");
        var lines=new String(echo.getInputStream().readAllBytes(),StandardCharsets.UTF_8).lines().toList();
        if(lines.size()!=values.length)throw new AssertionError("Argument count changed");
        Process direct=new ProcessBuilder(javaCommand("--echo", values[4])).start();
        if(!direct.waitFor(15,TimeUnit.SECONDS)||direct.exitValue()!=17)throw new AssertionError("Direct JVM baseline failed");
        String directUnicode=new String(direct.getInputStream().readAllBytes(),StandardCharsets.UTF_8).trim();
        if(!directUnicode.equals(lines.get(4)))throw new AssertionError("Launcher regresses JVM Unicode argument behavior");
        if(!Base64.getEncoder().encodeToString(values[4].getBytes(StandardCharsets.UTF_8)).equals(directUnicode))
            System.out.println("JVM_NATIVE_ARGUMENT_UNICODE_LIMIT_PRESENT_IN_DIRECT_BASELINE");
        for(int i=0;i<values.length-1;i++)if(!values[i].equals(new String(Base64.getDecoder().decode(lines.get(i)),StandardCharsets.UTF_8)))
            throw new AssertionError("Argument quoting changed at " + i + ": expected=["+values[i]+"] actual=["+new String(Base64.getDecoder().decode(lines.get(i)),StandardCharsets.UTF_8)+"]");
        if(!new String(echo.getErrorStream().readAllBytes(),StandardCharsets.UTF_8).contains("STDERR_FIXTURE"))
            throw new AssertionError("Stderr not propagated");
        var environmentProbe = new ProcessBuilder(wrap(launcher,javaCommand("--environment")));
        environmentProbe.environment().put("ORBIT_TEST_PARENT_SECRET","synthetic-test-secret");
        environmentProbe.environment().put("JAVA_TOOL_OPTIONS","-Dorbit.test.injected=true");
        Process environmentWorker = environmentProbe.start();
        try {
            if (!environmentWorker.waitFor(15,TimeUnit.SECONDS) || environmentWorker.exitValue()!=0)
                throw new AssertionError("Worker environment isolation proof failed");
            if (!new String(environmentWorker.getInputStream().readAllBytes(),StandardCharsets.UTF_8)
                    .contains("WORKER_ENVIRONMENT_PROOF_PASSED"))
                throw new AssertionError("Worker environment proof marker missing");
        } finally {
            if (environmentWorker.isAlive()) environmentWorker.destroyForcibly();
        }
        Path root=Files.createTempDirectory("orbit-worker-host-proof-");
        Process supervisor=null;
        List<ProcessHandle> owned=new ArrayList<>();
        try {
            supervisor=new ProcessBuilder(javaCommand("--supervisor",launcher.toString(),root.toString())).start();
            var host=readIdentity(root.resolve("launcher.pid"));owned.add(host);
            var worker=readIdentity(root.resolve("worker.pid"));owned.add(worker);
            var descendant=readIdentity(root.resolve("descendant.pid"));owned.add(descendant);
            if(!supervisor.destroyForcibly().waitFor(15,TimeUnit.SECONDS))throw new AssertionError("Supervisor did not exit");
            assertExit(host);assertExit(worker);assertExit(descendant);
            System.out.println("ACTUAL_WORKER_HOST_LIFECYCLE_PROOF_PASSED");
        } finally {
            if(supervisor!=null&&supervisor.isAlive())supervisor.destroyForcibly();
            owned.forEach(p->{if(p.isAlive())p.destroyForcibly();});
            try(var paths=Files.walk(root)){
                for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);
            }
        }
    }
}
