package com.github.exchange.service;

import com.github.exchange.StockExchangePlugin;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class BackupService {

    private final StockExchangePlugin plugin;

    public BackupService(StockExchangePlugin plugin) {
        this.plugin = plugin;
    }

    public synchronized File backupNow() throws IOException {
        File dataFolder = plugin.getDataFolder();
        File backupFolder = new File(dataFolder, "backups");
        if (!backupFolder.exists() && !backupFolder.mkdirs()) {
            throw new IOException("Could not create backup directory");
        }
        String timestamp = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
        File target = new File(backupFolder, "stockexchange-" + timestamp + ".zip");
        try (ZipOutputStream output = new ZipOutputStream(new FileOutputStream(target))) {
            List<File> files = new ArrayList<>();
            try (java.util.stream.Stream<java.nio.file.Path> paths =
                         Files.walk(dataFolder.toPath())) {
                paths.filter(Files::isRegularFile)
                        .map(java.nio.file.Path::toFile)
                        .filter(file -> !isInside(file, backupFolder))
                        .filter(file -> !".stockexchange.lock".equals(file.getName()))
                        .forEach(files::add);
            }
            files.sort(Comparator.comparing(File::getAbsolutePath));
            for (File file : files) {
                String relative = dataFolder.toPath().relativize(file.toPath())
                        .toString().replace(File.separatorChar, '/');
                output.putNextEntry(new ZipEntry(relative));
                try (FileInputStream input = new FileInputStream(file)) {
                    byte[] buffer = new byte[8192];
                    int read;
                    while ((read = input.read(buffer)) >= 0) {
                        output.write(buffer, 0, read);
                    }
                }
                output.closeEntry();
            }
        }
        prune(backupFolder);
        return target;
    }

    private void prune(File backupFolder) {
        int keep = Math.max(1, plugin.getConfig().getInt("backup.keep", 10));
        File[] backups = backupFolder.listFiles((dir, name) -> name.endsWith(".zip"));
        if (backups == null || backups.length <= keep) return;
        java.util.Arrays.sort(backups,
                Comparator.comparingLong(File::lastModified).reversed());
        for (int i = keep; i < backups.length; i++) {
            if (!backups[i].delete()) {
                plugin.getLogger().warning("Could not delete old backup "
                        + backups[i].getName());
            }
        }
    }

    private boolean isInside(File file, File directory) {
        return file.toPath().normalize().startsWith(directory.toPath().normalize());
    }
}
