package local.lolproject.replay;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class HoldoutVideosTest {
    @TempDir Path root;

    @Test void rejectsRenamedHistoryAndCopiesWithinTheNewBatch() throws IOException {
        var original = Files.writeString(root.resolve("old.mp4"), "video");
        var copy = Files.copy(original, root.resolve("copy.mp4"));
        var different = Files.writeString(root.resolve("new.mp4"), "other");
        var old = List.of(original.toString());
        var fresh = List.of(different.toString());
        HoldoutVideos.check(old, fresh);
        assertThrows(IllegalArgumentException.class, () -> HoldoutVideos.check(old, List.of(copy.toString())));
        assertThrows(IllegalArgumentException.class, () ->
                HoldoutVideos.check(fresh, List.of(original.toString(), copy.toString())));
    }

    @Test void missingInputsCannotPassAsIndependentData() throws IOException {
        var history = List.of(Files.writeString(root.resolve("history"), "old").toString());
        assertThrows(IllegalArgumentException.class, () -> HoldoutVideos.check(List.of(), history));
        assertThrows(IllegalArgumentException.class, () -> HoldoutVideos.check(history, List.of()));
        for (var bad : List.of("", root.resolve("missing").toString(), Files.createFile(root.resolve("empty")).toString())) {
            assertThrows(IOException.class, () -> HoldoutVideos.check(history, List.of(bad)));
        }
    }
}
