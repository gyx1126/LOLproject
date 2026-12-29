package local.lolproject.replay;

import java.awt.Color;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;

import local.lolproject.replay.vision.ReplayVision;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.LinkedMultiValueMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.servlet.multipart.max-file-size=1KB",
        "spring.servlet.multipart.max-request-size=4KB"
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ReplayApplicationTests {

    @TempDir
    static Path replayDirectory;

    @DynamicPropertySource
    static void configureStorage(DynamicPropertyRegistry registry) {
        registry.add("replay.directory", () -> replayDirectory.toString());
    }

    @Autowired
    TestRestTemplate client;

    @Value("${replay.ffmpeg:}")
    String configuredFfmpeg;

    @Test
    void servesTheReplayPage() {
        ResponseEntity<byte[]> page = client.getForEntity("/", byte[].class);

        assertThat(page.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(page.getBody()).isNotNull();
        assertThat(new String(page.getBody(), StandardCharsets.UTF_8))
                .contains("英雄联盟录像复盘", "/replay.js", "id=\"video-file\"", "id=\"frame-button\"",
                        "id=\"generate-trade-review\"");
        assertThat(client.getForEntity("/replay.js", String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(client.getForEntity("/trade-review.js", String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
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
    void repeatedVideoReusesLocationAndChecksPageBounds() {
        byte[] content = {31, 32, 33};
        var first = upload("first.mp4", content);
        var again = upload("renamed.mp4", content);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(again.getHeaders().getLocation()).isEqualTo(first.getHeaders().getLocation());
        assertThat(again.getBody()).contains("\"duplicate\":true");
        var page = client.getForObject("/api/replays?page=1&size=50", ReplayCatalog.Page.class);
        assertThat(page.items()).extracting(ReplayCatalog.Entry::name).contains("first.mp4").doesNotContain("renamed.mp4");
        for (String query : List.of("page=0", "size=0", "size=51")) {
            assertThat(client.getForEntity("/api/replays?" + query, String.class).getStatusCode())
                    .isEqualTo(HttpStatus.BAD_REQUEST);
        }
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

    @Test
    void rejectsNegativeFrameTimesAndUnknownReplays() {
        String url = "/api/replays/" + UUID.randomUUID() + "/frame?atMs=";

        assertThat(client.getForEntity(url + "-1", String.class).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(client.getForEntity(url + "0", String.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void extractsTheFrameVisibleAtAndBeforeTheColorChange() throws IOException, InterruptedException {
        String ffmpeg = requireFfmpeg();
        UUID id = UUID.randomUUID();
        assertThat(runFfmpeg(ffmpeg, "-v", "error", "-f", "lavfi", "-i", "color=red:s=32x32:r=10:d=1",
                "-f", "lavfi", "-i", "color=blue:s=32x32:r=10:d=1", "-filter_complex", "concat=n=2:v=1:a=0",
                "-c:v", "mpeg4", replayDirectory.resolve(id + ".mp4").toString())).isTrue();

        String url = "/api/replays/" + id + "/frame?atMs=";
        assertThat(frameColorAt(url + "0").getRed()).isGreaterThan(200);
        assertThat(frameColorAt(url + "999").getRed()).isGreaterThan(200);
        assertThat(frameColorAt(url + "1000").getBlue()).isGreaterThan(200);
        assertThat(client.getForEntity(url + "5000", String.class).getStatusCode())
                .isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);

        String submitUrl = "/api/replays/" + id + "/frame-jobs?atMs=1000";
        ResponseEntity<FrameJobController.JobView> queued =
                client.postForEntity(submitUrl, null, FrameJobController.JobView.class);
        assertThat(queued.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(queued.getBody()).isNotNull();
        String statusUrl = queued.getHeaders().getLocation().getPath();
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            FrameJobController.JobView result = client.getForObject(statusUrl, FrameJobController.JobView.class);
            assertThat(result.state()).isEqualTo(FrameJob.State.SUCCEEDED);
        });
        FrameJobController.JobView result = client.getForObject(statusUrl, FrameJobController.JobView.class);
        assertThat(result.atMs()).isEqualTo(1000);
        assertThat(frameColorAt(result.resultUrl().getPath()).getBlue()).isGreaterThan(200);
        var observation = client.getForEntity(statusUrl + "/observations", ReplayVision.Observation.class);
        assertThat(observation.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(observation.getBody()).isEqualTo(new ReplayVision.Observation(ReplayVision.Health.UNKNOWN,
                ReplayVision.Wave.UNKNOWN, ReplayVision.Camera.UNKNOWN));

        ResponseEntity<FrameJobController.JobView> reused =
                client.postForEntity(submitUrl, null, FrameJobController.JobView.class);
        assertThat(reused.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(reused.getBody().id()).isEqualTo(result.id());
    }

    @Test
    void reviewsCompletedFramesInOrderAndRejectsInvalidEvidence() throws IOException, InterruptedException {
        String ffmpeg = requireFfmpeg();
        UUID id = UUID.randomUUID();
        assertThat(runFfmpeg(ffmpeg, "-v", "error", "-f", "lavfi", "-i", "color=red:s=32x32:r=10:d=2",
                "-c:v", "mpeg4", replayDirectory.resolve(id + ".mp4").toString())).isTrue();

        UUID before = awaitFrameJob(id, 200, FrameJob.State.SUCCEEDED);
        UUID after = awaitFrameJob(id, 1100, FrameJob.State.SUCCEEDED);
        UUID failed = awaitFrameJob(id, 5000, FrameJob.State.FAILED);
        var queue = client.getForObject("/api/frame-jobs/queue", FrameDelivery.Status.class);
        assertThat(queue.capacity()).isEqualTo(9);
        assertThat(queue.deadLetters()).anyMatch(d -> d.jobId().equals(failed) && d.attempts() == 1);
        String path = "/api/replays/" + id + "/trade-review?beforeJobId={before}&afterJobId={after}";

        var response = client.getForEntity(path, TradeReview.class, before, after);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        var unknown = new ReplayVision.Observation(ReplayVision.Health.UNKNOWN, ReplayVision.Wave.UNKNOWN,
                ReplayVision.Camera.UNKNOWN);
        assertThat(response.getBody()).isEqualTo(new TradeReview(
                new TradeReview.Evidence(200, unknown), new TradeReview.Evidence(1100, unknown),
                TradeReview.HealthChange.UNKNOWN));
        assertThat(client.getForObject(path, TradeReview.class, before, after)).isEqualTo(response.getBody());

        String damagePath = path.replace("trade-review", "damage-analysis");
        var damage = client.postForObject(damagePath, null, DamageAnalysis.Result.class, before, after);
        assertThat(damage.cause()).isEqualTo("未知");
        assertThat(damage.times()).isEmpty();
        var saved = client.postForEntity(damagePath + "&hero=Garen&opponent=Darius", null,
                DamageAnalysis.Result.class, before, after);
        String savedId = saved.getHeaders().getFirst("X-Report-Id");
        assertThat(savedId).isNotBlank();
        var detail = client.getForObject("/api/reports/" + savedId, ReportStore.Detail.class);
        assertThat(detail.snapshot().damage()).isEqualTo(damage);
        assertThat(detail.snapshot().trade().review()).isEqualTo(response.getBody());
        assertThat(detail.summary().hero()).isEqualTo("Garen");
        assertThat(client.getForObject("/api/reports?hero=Garen&opponent=Darius", ReportStore.Page.class).total()).isOne();
        assertThat(client.getForEntity("/api/reports?from=20&until=10", String.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(client.getForEntity("/api/reports?size=51", String.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(client.getForEntity("/api/reports/" + UUID.randomUUID(), String.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(client.postForEntity(damagePath, null, String.class, after, before).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);

        assertThat(client.getForEntity(path, String.class, after, before).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(client.getForEntity(path, String.class, before, before).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(client.getForEntity(path, String.class, before, UUID.randomUUID()).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(client.getForEntity(path, String.class, before, failed).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        UUID otherReplay = UUID.randomUUID();
        assertThat(client.getForEntity(path.replace(id.toString(), otherReplay.toString()), String.class, before, after)
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    private UUID awaitFrameJob(UUID replayId, long atMs, FrameJob.State terminalState) {
        String submitUrl = "/api/replays/" + replayId + "/frame-jobs?atMs=" + atMs;
        var queued = client.postForEntity(submitUrl, null, FrameJobController.JobView.class);
        assertThat(queued.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        var job = queued.getBody();
        assertThat(job).isNotNull();
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(client.getForObject(job.statusUrl().getPath(), FrameJobController.JobView.class).state())
                        .isEqualTo(terminalState));
        return job.id();
    }

    @Test
    void canExtractAtZeroWhenTheVideoTrackStartsLater() throws IOException, InterruptedException {
        String ffmpeg = requireFfmpeg();
        UUID id = UUID.randomUUID();
        assertThat(runFfmpeg(ffmpeg, "-v", "error", "-f", "lavfi", "-i", "color=red:s=32x32:r=10:d=1",
                "-f", "lavfi", "-i", "anullsrc=r=8000:cl=mono:d=1", "-vf", "setpts=PTS+0.2/TB",
                "-c:v", "mpeg4", "-c:a", "aac", replayDirectory.resolve(id + ".mp4").toString())).isTrue();

        assertThat(frameColorAt("/api/replays/" + id + "/frame?atMs=0").getRed()).isGreaterThan(200);
    }

    private Color frameColorAt(String url) throws IOException {
        ResponseEntity<byte[]> response = client.getForEntity(url, byte[].class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_TYPE)).isEqualTo("image/png");
        assertThat(response.getBody()).isNotEmpty();
        return new Color(ImageIO.read(new ByteArrayInputStream(response.getBody())).getRGB(10, 10));
    }

    private String requireFfmpeg() throws InterruptedException {
        String ffmpeg = FfmpegFrameExtractor.resolveExecutable(configuredFfmpeg);
        try {
            assumeTrue(runFfmpeg(ffmpeg, "-version"), "FFmpeg is needed for the extraction integration test");
        } catch (IOException missingExecutable) {
            assumeTrue(false, "FFmpeg is needed for the extraction integration test");
        }
        return ffmpeg;
    }

    private boolean runFfmpeg(String executable, String... options) throws IOException, InterruptedException {
        var command = new ArrayList<String>();
        command.add(executable);
        command.addAll(List.of(options));
        Process process = new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        if (!process.waitFor(15, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            return false;
        }
        return process.exitValue() == 0;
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
