package local.lolproject.replay;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MatchStreamsTest {
    @Test void scopesReadsSharesSnapshotsAndBoundsSubscriptions() throws Exception {
        var store = mock(MatchRunStore.class);
        var streams = new MatchStreams(store);
        var replay = UUID.randomUUID();
        var run = UUID.randomUUID();
        when(store.find(replay, run)).thenReturn(new MatchRunStore.Status(replay,"DONE",null,"",run));
        try {
            assertEquals(404, assertThrows(ResponseStatusException.class,
                () -> streams.open(UUID.randomUUID(),run,0)).getStatusCode().value());
            for (int i=0;i<64;i++) streams.open(replay,run,5);
            assertEquals(429, assertThrows(ResponseStatusException.class,
                () -> streams.open(replay,run,0)).getStatusCode().value());
            clearInvocations(store);
            streams.tick();
            verify(store,times(1)).find(replay,run);
            for (int i=0;i<200 && streams.size()>0;i++) Thread.sleep(10);
            assertEquals(0,streams.size());
        } finally { streams.stop(); }
    }
}
