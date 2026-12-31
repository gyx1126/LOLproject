package local.lolproject.replay;

import local.lolproject.replay.video.FrameAnalyzer;

import local.lolproject.replay.video.VideoFrames;
import local.lolproject.replay.vision.ReplayVision;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class VideoConfiguration {
    @Bean VideoFrames videoFrames(VideoFrames.Source source, VideoFrames.Decoder decoder) {
        return new VideoFrames(source, decoder);
    }

    @Bean FrameAnalyzer<ReplayVision.Observation> observations(ReplayVision vision) {
        return vision::inspect;
    }

    @Bean ReplayVision replayVision() { return new ReplayVision(); }
}
