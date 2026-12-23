package local.lolproject.replay;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.UUID;
import javax.imageio.ImageIO;

import local.lolproject.replay.vision.ReplayVision;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
class FrameObservations {
    private final FrameJobs jobs;
    private final ReplayVision vision = new ReplayVision();

    FrameObservations(FrameJobs jobs) {
        this.jobs = jobs;
    }

    ReplayVision.Observation inspect(UUID id) throws IOException {
        var image = ImageIO.read(new ByteArrayInputStream(jobs.result(id)));
        if (image == null) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "无法读取抽取的画面。");
        }
        return vision.inspect(image);
    }
}
