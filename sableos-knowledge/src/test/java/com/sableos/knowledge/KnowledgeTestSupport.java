package com.sableos.knowledge;

import com.sableos.core.knowledge.EmbeddingProvider;
import com.sableos.core.knowledge.KnowledgeBase;
import com.sableos.core.knowledge.KnowledgeCreateRequest;
import com.sableos.core.knowledge.RetrievalOptions;
import com.sableos.knowledge.parser.DocumentParser;
import com.sableos.knowledge.parser.DocumentSecurityValidator;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;

/** 063 测试共享装配：真实解析器 + 内存存储 + 可选离线 embedding。 */
final class KnowledgeTestSupport {

  private KnowledgeTestSupport() {}

  record Fixture(
      Path root,
      InMemoryKnowledgeStore store,
      TwoStageIndexPipeline pipeline,
      LocalKnowledgeBackend backend,
      EmbeddingProviderRegistry embeddings) {}

  static Fixture fixture(Path root, List<EmbeddingProviderDefinition> definitions) {
    return fixture(root, definitions, Duration.ofSeconds(30));
  }

  static Fixture fixture(
      Path root, List<EmbeddingProviderDefinition> definitions, Duration retrievalTimeout) {
    InMemoryKnowledgeStore store = new InMemoryKnowledgeStore();
    EmbeddingProviderRegistry registry =
        new EmbeddingProviderRegistry(
            !definitions.isEmpty(),
            definitions.isEmpty() ? "" : definitions.get(0).name(),
            definitions);
    return fixture(root, store, registry, retrievalTimeout);
  }

  static Fixture fixtureWithProviders(
      Path root, Map<String, EmbeddingProvider> providers, Duration retrievalTimeout) {
    InMemoryKnowledgeStore store = new InMemoryKnowledgeStore();
    String defaultProvider = providers.keySet().stream().sorted().findFirst().orElse("");
    EmbeddingProviderRegistry registry =
        new EmbeddingProviderRegistry(!providers.isEmpty(), defaultProvider, providers);
    return fixture(root, store, registry, retrievalTimeout);
  }

  private static Fixture fixture(
      Path root,
      InMemoryKnowledgeStore store,
      EmbeddingProviderRegistry registry,
      Duration retrievalTimeout) {
    TwoStageIndexPipeline pipeline =
        new TwoStageIndexPipeline(
            store,
            registry,
            new DocumentSecurityValidator(root, DocumentSecurityValidator.DEFAULT_MAX_FILE_BYTES),
            new DocumentParser(),
            new KnowledgePipelineOptions(4, 64, Duration.ofSeconds(30)));
    LocalKnowledgeBackend backend =
        new LocalKnowledgeBackend(
            store,
            pipeline,
            registry,
            new RetrievalOptions(5, 20, 60, 1.0d, 1.0d, retrievalTimeout, Duration.ofSeconds(30)),
            120,
            20);
    return new Fixture(root, store, pipeline, backend, registry);
  }

  static Fixture mockFixture(Path root) {
    return fixture(
        root,
        List.of(
            new EmbeddingProviderDefinition(
                "eval-mock", "mock", null, null, "mock-embedding", 64, Duration.ofSeconds(5))));
  }

  static KnowledgeBase createKnowledgeBase(
      LocalKnowledgeBackend backend, String name, String embeddingProvider) {
    return backend.create(
        new KnowledgeCreateRequest(null, name, null, embeddingProvider, null, null, 120, 20));
  }

  static Path write(Path root, String name, String content) throws IOException {
    Path file = root.resolve(name);
    Files.createDirectories(file.getParent() == null ? root : file.getParent());
    Files.writeString(file, content, StandardCharsets.UTF_8);
    return file;
  }

  static Path writeBytes(Path root, String name, byte[] content) throws IOException {
    Path file = root.resolve(name);
    Files.write(file, content);
    return file;
  }

  static Path writePdf(Path root, String name, String text) throws IOException {
    Path file = root.resolve(name);
    try (PDDocument document = new PDDocument()) {
      PDPage page = new PDPage();
      document.addPage(page);
      try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
        stream.beginText();
        stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
        stream.newLineAtOffset(72, 720);
        stream.showText(text);
        stream.endText();
      }
      document.save(file.toFile());
    }
    return file;
  }

  static Path writeEncryptedPdf(Path root, String name) throws IOException {
    Path file = root.resolve(name);
    try (PDDocument document = new PDDocument()) {
      document.addPage(new PDPage());
      StandardProtectionPolicy policy =
          new StandardProtectionPolicy("owner-secret", "user-secret", new AccessPermission());
      policy.setEncryptionKeyLength(128);
      document.protect(policy);
      document.save(file.toFile());
    }
    return file;
  }
}
