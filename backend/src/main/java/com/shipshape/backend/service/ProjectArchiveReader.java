package com.shipshape.backend.service;

import com.shipshape.backend.dto.ProjectFile;
import com.shipshape.backend.exception.BadRequestException;
import org.apache.commons.compress.archivers.zip.UnixStat;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;
import org.apache.commons.compress.utils.InputStreamStatistics;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;

/** Reads a single bounded ZIP into request-scoped text inputs. Never extracts to disk. */
final class ProjectArchiveReader {
    static final int MAX_ARCHIVE_BYTES = 1_000_000;
    private static final int MAX_ENTRIES = 240;
    private static final int MAX_RATIO = 100;
    private static final Set<String> ARCHIVE_SUFFIXES = Set.of("zip", "jar", "war", "ear", "7z", "rar", "tar", "tgz", "gz", "bz2", "xz", "zst");

    private ProjectArchiveReader() { }

    static List<ProjectFile> read(MultipartFile part, ProjectInputService input) {
        if (part == null || part.getSize() > MAX_ARCHIVE_BYTES) {
            throw new BadRequestException("Supply a ZIP archive of at most 1,000,000 bytes");
        }
        try (var stream = part.getInputStream()) {
            byte[] content = stream.readNBytes(MAX_ARCHIVE_BYTES + 1);
            if (content.length > MAX_ARCHIVE_BYTES) {
                throw new BadRequestException("ZIP archive is too large");
            }
            if (!prefix(content, 'P', 'K', 3, 4)) {
                throw new BadRequestException("Supply a nonempty single-volume ZIP archive");
            }
            try (var zip = ZipFile.builder().setByteArray(content).setCharset(StandardCharsets.UTF_8)
                    .setUseUnicodeExtraFields(false).get()) {
                return readEntries(zip, content.length, input);
            }
        } catch (IOException | IllegalArgumentException ex) {
            throw new BadRequestException("ZIP archive could not be read safely");
        }
    }

    private static List<ProjectFile> readEntries(ZipFile zip, int archiveSize, ProjectInputService input) throws IOException {
        List<ArchiveFile> sources = new ArrayList<>();
        Map<String, Boolean> paths = new HashMap<>();
        long bytes = 0;
        var entries = zip.getEntries();
        while (entries.hasMoreElements()) {
            if (paths.size() >= MAX_ENTRIES) throw new BadRequestException("ZIP archive contains too many entries");
            var entry = entries.nextElement();
            String path = entryPath(entry);
            if (paths.putIfAbsent(path, entry.isDirectory()) != null) throw new BadRequestException("Duplicate ZIP path");
            long size = entry.getSize();
            long compressed = entry.getCompressedSize();
            long offset = entry.getDataOffset();
            if (size < 0 || compressed < 0 || offset < 0 || compressed > archiveSize - offset
                    || !zip.canReadEntryData(entry) || (entry.getMethod() != ZipEntry.STORED && entry.getMethod() != ZipEntry.DEFLATED)) {
                throw new BadRequestException("Unsupported ZIP entry");
            }
            if (entry.isDirectory()) {
                if (size != 0) throw new BadRequestException("Unsupported ZIP directory entry");
                continue;
            }
            if (sources.size() >= ProjectInputService.MAX_FILE_COUNT || size > ProjectInputService.MAX_FILE_BYTES
                    || size > ProjectInputService.MAX_TOTAL_BYTES - bytes) {
                throw new BadRequestException("ZIP contents exceed project size limits");
            }
            checkRatio(size, compressed);
            if (archiveSuffix(path)) throw new BadRequestException("Nested archives are not supported");
            bytes += size;
            sources.add(new ArchiveFile(path, entry));
        }
        if (sources.isEmpty()) throw new BadRequestException("ZIP archive contains no files");
        for (String path : paths.keySet()) {
            for (int slash = path.indexOf('/'); slash >= 0; slash = path.indexOf('/', slash + 1)) {
                if (Boolean.FALSE.equals(paths.get(path.substring(0, slash)))) {
                    throw new BadRequestException("ZIP file and directory paths conflict");
                }
            }
        }
        List<ProjectFile> files = new ArrayList<>();
        for (var source : sources) {
            if (Thread.currentThread().isInterrupted()) throw new BadRequestException("ZIP reading was interrupted");
            var entry = source.entry();
            try (var data = zip.getInputStream(entry)) {
                byte[] record = data.readNBytes((int) entry.getSize() + 1);
                var checksum = new CRC32();
                checksum.update(record);
                if (record.length != entry.getSize() || checksum.getValue() != entry.getCrc()) {
                    throw new BadRequestException("ZIP entry integrity check failed");
                }
                if (entry.getMethod() == ZipEntry.DEFLATED) {
                    if (!(data instanceof InputStreamStatistics stats)) throw new BadRequestException("ZIP compression could not be checked");
                    checkRatio(record.length, stats.getCompressedCount());
                }
                if (archiveBytes(record)) throw new BadRequestException("Nested archives are not supported");
                files.add(input.projectFile(source.path(), record));
            }
        }
        return files;
    }

    private static String entryPath(ZipArchiveEntry entry) {
        int type = entry.getUnixMode() & UnixStat.FILE_TYPE_FLAG;
        int expected = entry.isDirectory() ? UnixStat.DIR_FLAG : UnixStat.FILE_FLAG;
        if (entry.isUnixSymlink() || (type != 0 && type != expected)) {
            throw new BadRequestException("ZIP links and special files are not supported");
        }
        String name = entry.getName();
        if (name.indexOf('\uFFFD') >= 0 || name.chars().anyMatch(Character::isISOControl)) {
            throw new BadRequestException("Invalid ZIP entry name");
        }
        return ProjectInputService.normalizePath(entry.isDirectory() ? name.substring(0, name.length() - 1) : name);
    }

    private static void checkRatio(long size, long compressed) {
        if (compressed < 0 || size > Math.max(1L, compressed) * MAX_RATIO) {
            throw new BadRequestException("ZIP compression ratio exceeds the supported limit");
        }
    }

    private static boolean archiveSuffix(String path) {
        int dot = path.lastIndexOf('.');
        return dot >= 0 && ARCHIVE_SUFFIXES.contains(path.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    private static boolean archiveBytes(byte[] b) {
        return prefix(b, 'P', 'K', 3, 4) || prefix(b, 'P', 'K', 5, 6) || prefix(b, 'P', 'K', 7, 8)
                || prefix(b, 0x1f, 0x8b) || prefix(b, 'B', 'Z', 'h') || prefix(b, '7', 'z', 0xbc, 0xaf, 0x27, 0x1c)
                || prefix(b, 'R', 'a', 'r', '!') || prefix(b, 0xfd, '7', 'z', 'X', 'Z', 0) || prefix(b, 0x28, 0xb5, 0x2f, 0xfd)
                || (b.length >= 262 && "ustar".equals(new String(b, 257, 5, StandardCharsets.US_ASCII)));
    }

    private static boolean prefix(byte[] b, int... magic) {
        if (b.length < magic.length) return false;
        for (int i = 0; i < magic.length; i++) if (Byte.toUnsignedInt(b[i]) != magic[i]) return false;
        return true;
    }

    private record ArchiveFile(String path, ZipArchiveEntry entry) { }
}
