package com.tico.mineagent.agent.python;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** A fresh bounded CPython worker builds data-only plans; it never receives a game object. */
public final class PythonProcess {
    public static final int MAX_CODE = 65_536;
    public static final int MAX_OUTPUT = 8 * 1024 * 1024;
    public static String resource(String name) throws Exception {
        try (InputStream in = PythonProcess.class.getResourceAsStream("/data/mineagent/python/" + name)) {
            if (in == null) throw new IllegalStateException("Missing Python runtime resource: " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
    public static String executable() {
        String configured = System.getProperty("mineagent.python", System.getenv("MINEAGENT_PYTHON"));
        if (configured != null && !configured.isBlank()) return configured;
        Path forge = Path.of(System.getProperty("user.home"), "miniforge3", isWindows() ? "python.exe" : "bin/python");
        return Files.isRegularFile(forge) ? forge.toString() : isWindows() ? "python" : "python3";
    }
    private static boolean isWindows() { return System.getProperty("os.name").toLowerCase().contains("win"); }
    public static JsonObject run(JsonObject request) throws Exception {
        String code = request.get("code").getAsString();
        if (code.isBlank() || code.length() > MAX_CODE) throw new IllegalArgumentException("Python code requires 1..65536 characters.");
        // The bootstrap is short enough for Windows command-line limits. Trusted source and
        // user code travel over stdin, never through a shell or an interpolated command line.
        String bootstrap = "import sys,json; d=json.loads(sys.stdin.buffer.readline()); exec(compile(d.pop('runtime'),'<mineagent-runtime>','exec'),{'REQUEST':d})";
        JsonObject payload = request.deepCopy();
        payload.addProperty("runtime", resource("noise.py") + "\n" + resource("api.py") + "\n" + resource("worker.py"));
        ProcessBuilder builder = new ProcessBuilder(executable(), "-I", "-S", "-u", "-c", bootstrap);
        var inherited = new java.util.HashMap<>(builder.environment());
        builder.environment().clear();
        for (String key : List.of("SystemRoot", "WINDIR", "PATH", "TEMP", "TMP", "LANG")) {
            String value = inherited.get(key); if (value != null) builder.environment().put(key, value);
        }
        Process process;
        try { process = builder.start(); }
        catch (Exception e) { throw new IllegalStateException("Cannot start Python 3. Set MINEAGENT_PYTHON or -Dmineagent.python to an executable path. " + e.getMessage(), e); }
        List<CompletableFuture<?>> jobs = new ArrayList<>();
        var stdout = read(process.getInputStream(), process); jobs.add(stdout);
        var stderr = read(process.getErrorStream(), process); jobs.add(stderr);
        var input = CompletableFuture.runAsync(() -> {
            try (var stream = process.getOutputStream()) { stream.write((payload + "\n").getBytes(StandardCharsets.UTF_8)); }
            catch (Exception e) { throw new IllegalStateException(e); }
        }); jobs.add(input);
        try {
            if (!process.waitFor(20, TimeUnit.SECONDS)) throw new IllegalArgumentException("Python worker exceeded 20 seconds; no script edits were applied.");
            input.get(2, TimeUnit.SECONDS);
            String output = stdout.get(2, TimeUnit.SECONDS), error = stderr.get(2, TimeUnit.SECONDS);
            if (process.exitValue() != 0) throw new IllegalArgumentException("Python worker exited " + process.exitValue() + ": " + error.substring(0, Math.min(4096, error.length())));
            JsonObject result = JsonParser.parseString(output).getAsJsonObject();
            if (!result.get("ok").getAsBoolean()) throw new IllegalArgumentException(result.get("error").getAsString());
            return result;
        } finally {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            for (var job : jobs) if (!job.isDone()) job.cancel(true);
        }
    }
    private static CompletableFuture<String> read(InputStream stream, Process process) {
        return CompletableFuture.supplyAsync(() -> {
            try (stream; var out = new java.io.ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192]; int size;
                while ((size = stream.read(buffer)) >= 0) {
                    if (out.size() + size > MAX_OUTPUT) { process.destroyForcibly(); throw new IllegalArgumentException("Python output exceeded 8 MiB."); }
                    out.write(buffer, 0, size);
                }
                return out.toString(StandardCharsets.UTF_8);
            } catch (Exception e) { throw new IllegalStateException(e); }
        });
    }
    private PythonProcess() {}
}
