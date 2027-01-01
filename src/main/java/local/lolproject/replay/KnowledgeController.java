package local.lolproject.replay;

import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class KnowledgeController {
    private final KnowledgeIndex index;

    KnowledgeController(KnowledgeIndex index) { this.index = index; }

    @PostMapping("/api/knowledge/reload")
    KnowledgeIndex.Update reload() {
        try {
            return index.reload();
        } catch (IOException invalid) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "导入失败，保留当前索引。请检查知识目录和文档格式。");
        }
    }
}
