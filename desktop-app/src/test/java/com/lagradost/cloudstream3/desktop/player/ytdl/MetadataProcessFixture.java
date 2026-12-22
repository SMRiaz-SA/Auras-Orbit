package com.lagradost.cloudstream3.desktop.player.ytdl;

public final class MetadataProcessFixture {
    public static void main(String[] args) throws Exception {
        switch (args[0]) {
            case "ok":
                System.err.print("private diagnostic");
                System.out.print("{\"title\":\"test\"}");
                break;
            case "large":
                for (int i = 0; i < 10000; i++) System.out.print("0123456789");
                break;
            case "sleep":
                Thread.sleep(30000);
                break;
            case "inherited":
                String javaExecutable = new java.io.File(System.getProperty("java.home"), "bin/java").getAbsolutePath();
                new ProcessBuilder(javaExecutable, "-cp", System.getProperty("java.class.path"),
                        MetadataProcessFixture.class.getName(), "sleep").inheritIO().start();
                Thread.sleep(100);
                break;
            case "orphan":
                String executable = new java.io.File(System.getProperty("java.home"), "bin/java").getAbsolutePath();
                Process child = new ProcessBuilder(executable, "-cp", System.getProperty("java.class.path"),
                        MetadataProcessFixture.class.getName(), "sleep").inheritIO().start();
                java.nio.file.Files.writeString(java.nio.file.Path.of(args[1]), Long.toString(child.pid()));
                break;
            case "arguments":
                for (int i = 1; i < args.length; i++) {
                    if (i > 1) System.out.print("|");
                    System.out.print(java.util.Base64.getEncoder().encodeToString(args[i].getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                }
                break;
            default:
                System.exit(2);
        }
    }
}
