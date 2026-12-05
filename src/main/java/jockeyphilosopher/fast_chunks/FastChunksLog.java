package jockeyphilosopher.fast_chunks;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;

public final class FastChunksLog {
    private final String name;
    private final String header;
    private BufferedWriter writer;
    private boolean failed;

    public FastChunksLog(String name, String header) {
        this.name = name;
        this.header = header;
    }

    public synchronized void write(String line) {
        if (failed) {
            return;
        }
        try {
            if (writer == null) {
                rotate();
                writer = new BufferedWriter(new FileWriter(name, false));
                writer.write(header);
                writer.newLine();
            }
            writer.write(line);
            writer.newLine();
            writer.flush();
        } catch (IOException e) {
            failed = true;
            try {
                if (writer != null) {
                    writer.close();
                }
            } catch (IOException ignored) {
            }
            writer = null;
        }
    }

    private void rotate() {
        File current = new File(name);
        if (!current.exists()) {
            return;
        }
        File previous = new File(name + ".prev");
        if (previous.exists()) {
            previous.delete();
        }
        current.renameTo(previous);
    }
}