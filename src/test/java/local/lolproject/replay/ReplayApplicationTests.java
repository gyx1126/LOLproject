package local.lolproject.replay;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.LinkedMultiValueMap;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.servlet.multipart.max-file-size=1KB",
        "spring.servlet.multipart.max-request-size=4KB"
})
class ReplayApplicationTests {

    @TempDir
    static Path replayDirectory;

    @DynamicPropertySource
    static void configureStorage(DynamicPropertyRegistry registry) {
        registry.add("replay.directory", () -> replayDirectory.toString());
    }

    @Autowired
    TestRestTemplate client;

    @Test
    void servesTheReplayPage() {
        ResponseEntity<byte[]> page = client.getForEntity("/", byte[].class);

        assertThat(page.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(page.getBody()).isNotNull();
        assertThat(new String(page.getBody(), StandardCharsets.UTF_8))
                .contains("英雄联盟录像复盘", "/replay.js", "id=\"video-file\"");
        assertThat(client.getForEntity("/replay.js", String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void importsAReplayAndSupportsByteRangePlayback() {
        byte[] original = {10, 11, 12, 13, 14, 15};
        ResponseEntity<String> imported = upload("lane.MP4", original);

        assertThat(imported.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(imported.getHeaders().getLocation()).isNotNull();
        String url = imported.getHeaders().getLocation().getPath();
        assertThat(imported.getBody()).contains(url);

        ResponseEntity<byte[]> full = client.getForEntity(url, byte[].class);
        assertThat(full.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(full.getHeaders().getFirst(HttpHeaders.CONTENT_TYPE)).isEqualTo("video/mp4");
        assertThat(full.getBody()).containsExactly(original);

        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.RANGE, "bytes=2-4");
        ResponseEntity<byte[]> partial = client.exchange(url, HttpMethod.GET, new HttpEntity<>(headers), byte[].class);

        assertThat(partial.getStatusCode()).isEqualTo(HttpStatus.PARTIAL_CONTENT);
        assertThat(partial.getHeaders().getFirst(HttpHeaders.CONTENT_RANGE)).isEqualTo("bytes 2-4/6");
        assertThat(partial.getBody()).containsExactly((byte) 12, (byte) 13, (byte) 14);
    }

    @Test
    void rejectsAnEmptyOrUnsupportedUpload() {
        assertThat(upload("empty.mp4", new byte[0]).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(upload("lane.webm", new byte[] {1}).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void rejectsAnUploadOverTheConfiguredLimit() {
        assertThat(upload("large.mp4", new byte[1025]).getStatusCode()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
    }

    @Test
    void returnsNotFoundForAnUnknownReplay() {
        String url = "/api/replays/" + UUID.randomUUID() + "/video";

        assertThat(client.getForEntity(url, byte[].class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    private ResponseEntity<String> upload(String filename, byte[] contents) {
        var form = new LinkedMultiValueMap<String, Object>();
        form.add("video", new ByteArrayResource(contents) {
            @Override
            public String getFilename() {
                return filename;
            }
        });
        return client.postForEntity("/api/replays", form, String.class);
    }
}
