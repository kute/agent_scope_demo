package org.example.scaffold.rag;

import io.agentscope.core.message.TextBlock;
import io.agentscope.core.rag.Knowledge;
import io.agentscope.core.rag.model.Document;
import io.agentscope.core.rag.model.DocumentMetadata;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.example.scaffold.properties.RagProperties;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;

/**
 * RAG 启动导入器：在应用启动时把指定目录下的文本/Markdown 文件切分并写入知识库。
 *
 * <p>仅作为本地示例的轻量导入方式；生产环境建议使用独立的文档入库任务。
 */
@Slf4j
public class RagIngestRunner implements ApplicationRunner {

    private final Knowledge knowledge;
    private final RagProperties properties;

    /**
     * 创建启动导入器。
     *
     * @param knowledge 知识库
     * @param properties RAG 配置
     */
    public RagIngestRunner(Knowledge knowledge, RagProperties properties) {
        this.knowledge = knowledge;
        this.properties = properties;
    }

    @Override
    public void run(ApplicationArguments args) {
        String dir = properties.getIngestDir();
        if (dir == null || dir.isBlank()) {
            log.warn("[rag] 已开启 ingest-enabled 但未配置 ingest-dir，跳过导入");
            return;
        }
        Path root = Path.of(dir).toAbsolutePath().normalize();
        if (!Files.isDirectory(root)) {
            log.warn("[rag] ingest-dir 不存在或不是目录：{}", root);
            return;
        }
        List<Document> documents = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(root)) {
            paths.filter(Files::isRegularFile)
                    .filter(this::isSupported)
                    .sorted()
                    .forEach(path -> documents.addAll(readChunks(root, path)));
        } catch (IOException e) {
            log.warn("[rag] 扫描 ingest-dir 失败：{}", root, e);
            return;
        }
        if (documents.isEmpty()) {
            log.info("[rag] ingest-dir 未发现可导入文档：{}", root);
            return;
        }
        knowledge.addDocuments(documents).block();
        log.info("[rag] 文档导入完成：filesDir={}，chunks={}", root, documents.size());
    }

    private boolean isSupported(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".txt") || name.endsWith(".md") || name.endsWith(".markdown");
    }

    private List<Document> readChunks(Path root, Path file) {
        try {
            long size = Files.size(file);
            if (size > properties.getMaxIngestFileBytes()) {
                log.warn("[rag] 跳过超大文件：file={}，bytes={}", file.getFileName(), size);
                return List.of();
            }
            String content = Files.readString(file, StandardCharsets.UTF_8);
            String docId = root.relativize(file).toString().replace('\\', '/');
            List<String> chunks = split(content, properties.getChunkSize(), properties.getChunkOverlap());
            List<Document> documents = new ArrayList<>(chunks.size());
            for (int i = 0; i < chunks.size(); i++) {
                String chunk = chunks.get(i);
                DocumentMetadata metadata = DocumentMetadata.builder()
                        .content(TextBlock.builder().text(chunk).build())
                        .docId(docId)
                        .chunkId(docId + "#" + i)
                        .payload(Map.of("source", docId, "chunkIndex", i))
                        .build();
                documents.add(new Document(metadata));
            }
            return documents;
        } catch (IOException e) {
            log.warn("[rag] 读取文档失败：file={}，error={}", file.getFileName(),
                    e.getClass().getSimpleName());
            return List.of();
        }
    }

    /** 按固定字符块 + 重叠窗口切分文本。 */
    static List<String> split(String content, int chunkSize, int overlap) {
        if (content == null || content.isBlank()) {
            return List.of();
        }
        int size = Math.max(1, chunkSize);
        int step = Math.max(1, size - Math.max(0, Math.min(overlap, size - 1)));
        List<String> chunks = new ArrayList<>();
        for (int start = 0; start < content.length(); start += step) {
            int end = Math.min(content.length(), start + size);
            String chunk = content.substring(start, end).trim();
            if (!chunk.isEmpty()) {
                chunks.add(chunk);
            }
            if (end >= content.length()) {
                break;
            }
        }
        return chunks;
    }
}
