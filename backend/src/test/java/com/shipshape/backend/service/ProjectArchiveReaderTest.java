package com.shipshape.backend.service;

import com.shipshape.backend.dto.ProjectFileType;
import com.shipshape.backend.exception.BadRequestException;
import org.apache.commons.compress.archivers.zip.UnixStat;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class ProjectArchiveReaderTest {
    private final ProjectInputService input = new ProjectInputService();

    @Test
    void classifiesDecodedFilesWithoutFlatteningPathsOrTreatingBinaryAsText() throws Exception {
        var archive = zip(entry("app/", ""), entry("app/Dockerfile", "FROM node:20"), new Entry("data.bin", new byte[]{0, 1}, 0));
        var context = input.buildArchiveContext(part(archive), "archive");
        assertEquals("ZIP_ARCHIVE", context.source());
        assertEquals(2, context.files().size());
        assertEquals("app/Dockerfile", context.files().get(0).path());
        assertEquals(ProjectFileType.DOCKERFILE, context.files().get(0).type());
        assertEquals(ProjectFileType.UNSUPPORTED, context.files().get(1).type());
        assertEquals("", context.files().get(1).content());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/sample.txt", "docs/../sample.txt", "C:/sample.txt", "docs//sample.txt"})
    void refusesNonProjectRelativeNames(String name) throws Exception {
        reject(zip(entry(name, "sample")));
    }

    @Test
    void refusesDuplicateNormalizedPathsAndDirectoryCollisions() throws Exception {
        reject(zip(entry("./sample.txt", "a"), entry("sample.txt", "b")));
        reject(zip(entry("sample", "a"), entry("sample/child", "b")));
    }

    @Test
    void refusesSymbolicLinksAndDoesNotRecurseIntoArchives() throws Exception {
        reject(zip(new Entry("link.txt", "fixture.txt".getBytes(StandardCharsets.UTF_8), UnixStat.LINK_FLAG | 0777)));
        reject(zip(new Entry("opaque.bin", zip(entry("fixture.txt", "sample")), 0)));
        reject(zip(entry("nested.zip", "not a text file")));
    }

    @Test
    void enforcesUploadSizeEntryCountExpansionAndContentBounds() throws Exception {
        reject(new byte[ProjectArchiveReader.MAX_ARCHIVE_BYTES + 1]);
        Entry[] many = new Entry[ProjectInputService.MAX_FILE_COUNT + 1];
        for (int i = 0; i < many.length; i++) many[i] = entry("fixture-" + i, "sample");
        reject(zip(many));
        reject(zip(entry("repetitive.txt", "x".repeat(5_000))));
        reject(zip(entry("large.txt", "x".repeat(ProjectInputService.MAX_FILE_BYTES + 1))));
    }

    @Test
    void rejectsMalformedAndEmptyArchivesWithSanitizedErrors() throws Exception {
        byte[] content = zip(entry("fixture.txt", "sample"));
        reject(Arrays.copyOf(content, content.length / 2));
        reject(zip());
    }

    private void reject(byte[] content) {
        assertThrows(BadRequestException.class, () -> input.buildArchiveContext(part(content), null));
    }

    static MockMultipartFile part(byte[] bytes) {
        return new MockMultipartFile("archive", "fixture.zip", "application/zip", bytes);
    }

    static Entry entry(String name, String text) {
        return new Entry(name, text.getBytes(StandardCharsets.UTF_8), 0);
    }

    static byte[] zip(Entry... entries) throws IOException {
        var buffer = new ByteArrayOutputStream();
        try (var output = new ZipArchiveOutputStream(buffer)) {
            for (var entry : entries) {
                var item = new ZipArchiveEntry(entry.path());
                if (entry.unixMode() != 0) item.setUnixMode(entry.unixMode());
                output.putArchiveEntry(item);
                output.write(entry.data());
                output.closeArchiveEntry();
            }
        }
        return buffer.toByteArray();
    }

    record Entry(String path, byte[] data, int unixMode) { }
}
