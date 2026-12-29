package local.lolproject.replay;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class ReplayApplication {

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("--migrate-jobs")) {
            if (args.length != 2) throw new IllegalArgumentException("请指定 SQLite 数据库路径");
            FrameJobMigration.run(java.nio.file.Path.of(args[1]));
            return;
        }
        SpringApplication.run(ReplayApplication.class, args);
    }
}
