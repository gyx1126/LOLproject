package local.lolproject.replay;

import local.lolproject.replay.video.FrameAnalyzer;

import local.lolproject.replay.video.VideoFrames;

import java.io.IOException;
import java.util.UUID;

import local.lolproject.replay.vision.ReplayVision;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
class FrameObservations {
    private final VideoFrames.Results jobs;
    private final FrameAnalyzer<ReplayVision.Observation> vision;

    FrameObservations(VideoFrames.Results jobs, FrameAnalyzer<ReplayVision.Observation> vision) {
        this.vision = vision;
        this.jobs = jobs;
    }

    ReplayVision.Observation inspect(UUID id) throws IOException {
        var bytes = jobs.result(id);
        try {
            return vision.inspect(VideoFrames.decode(bytes));
        } catch (IOException invalid) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "无法读取抽取的画面。");
        }
    }
}
