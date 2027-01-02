package local.lolproject.replay;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MatchMysqlIT {
    @Test void separatePools() throws Exception {
        try (var a = MysqlQueue.pool(); var b = MysqlQueue.pool()) {
            try (var c = a.getConnection()) {
                assertTrue(c.getCatalog().endsWith("_test"));
            }
            MysqlQueue.initialize(a);
            var one = new MatchRunStore(new MysqlFrameJobStore(a), new ObjectMapper());
            var two = new MatchRunStore(new MysqlFrameJobStore(b), new ObjectMapper());
            try {
                MatchRunTests.concurrent(one, two);
                one.heartbeat();
            } finally { one.close(); two.close(); }
        }
    }
}
