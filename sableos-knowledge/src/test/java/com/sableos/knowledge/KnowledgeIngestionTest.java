package com.sableos.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.knowledge.KnowledgeBase;
import com.sableos.core.knowledge.KnowledgeChunk;
import com.sableos.core.knowledge.KnowledgeDocument;
import com.sableos.core.knowledge.KnowledgeDocumentStatus;
import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import com.sableos.core.knowledge.KnowledgeGeneration;
import com.sableos.core.knowledge.KnowledgeGenerationStatus;
import com.sableos.core.knowledge.KnowledgeIngestResult;
import com.sableos.knowledge.parser.DocumentSecurityValidator;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** TC-063-01：六格式摄取、SHA-256 去重与坏样本的零脏数据保证。 */
class KnowledgeIngestionTest {

  @TempDir Path temp;

  @Test
  @DisplayName("TC-063-01 六类格式均生成带标题/行号/页号分块，重复上传幂等")
  void ingestsAllSixFormatsAndDeduplicates() throws IOException {
    KnowledgeTestSupport.Fixture fixture = KnowledgeTestSupport.fixture(temp, List.of());
    KnowledgeBase kb =
        KnowledgeTestSupport.createKnowledgeBase(fixture.backend(), "product-docs", null);

    KnowledgeIngestResult markdown =
        ingest(
            fixture,
            kb,
            KnowledgeTestSupport.write(
                temp, "guide.md", "# Laptop Guide\n\nBattery runtime is ten hours.\n"));
    assertThat(markdown.deduplicated()).isFalse();
    assertThat(markdown.chunkCount()).isPositive();

    ingest(fixture, kb, KnowledgeTestSupport.write(temp, "notes.txt", "plain text\nsecond line\n"));
    ingest(
        fixture,
        kb,
        KnowledgeTestSupport.write(
            temp,
            "page.html",
            "<html><head><title>HTML Handbook</title></head><body><h1>Setup</h1><p>Install safely.</p></body></html>"));
    ingest(
        fixture,
        kb,
        KnowledgeTestSupport.write(temp, "table.csv", "name,value\nalpha,1\nbeta,2\n"));
    ingest(
        fixture,
        kb,
        KnowledgeTestSupport.write(
            temp, "record.json", "{\"title\":\"JSON Record\",\"owner\":\"ops\",\"count\":2}"));
    ingest(fixture, kb, KnowledgeTestSupport.writePdf(temp, "manual.pdf", "PDF manual content"));

    KnowledgeGeneration active = fixture.store().activeGeneration(kb.id()).orElseThrow();
    assertThat(active.status()).isEqualTo(KnowledgeGenerationStatus.ACTIVE);
    assertThat(active.docCount()).isEqualTo(6);
    List<KnowledgeChunk> chunks = fixture.store().listChunks(active.id());
    assertThat(chunks).isNotEmpty();
    assertThat(chunks)
        .allSatisfy(
            chunk -> {
              assertThat(chunk.title()).isNotBlank();
              assertThat(chunk.startLine()).isPositive();
              assertThat(chunk.endLine()).isGreaterThanOrEqualTo(chunk.startLine());
              assertThat(chunk.citation()).startsWith("[" + kb.id() + ":");
            });
    assertThat(chunks.stream().filter(chunk -> chunk.docPath().endsWith(".pdf")).findFirst())
        .get()
        .satisfies(chunk -> assertThat(chunk.startPage()).isEqualTo(1));
    Set<String> paths =
        fixture.store().listDocuments(kb.id()).stream()
            .map(KnowledgeDocument::path)
            .collect(Collectors.toSet());
    assertThat(paths)
        .contains("guide.md", "notes.txt", "page.html", "table.csv", "record.json", "manual.pdf");
    assertThat(fixture.store().listDocuments(kb.id()))
        .allMatch(document -> document.status() == KnowledgeDocumentStatus.INDEXED);
    assertThat(fixture.store().listDocuments(kb.id()))
        .allMatch(document -> document.sha256().length() == 64);

    KnowledgeIngestResult duplicate = ingest(fixture, kb, temp.resolve("guide.md"));
    assertThat(duplicate.deduplicated()).isTrue();
    assertThat(duplicate.documentId()).isEqualTo(markdown.documentId());
    assertThat(duplicate.chunkCount()).isPositive();
    assertThat(fixture.store().listDocuments(kb.id())).hasSize(6);
  }

  @Test
  @DisplayName("TC-063-01 坏格式、超大、穿越、软链、非法 UTF-8、加密 PDF 全部拒绝且不落脏文档")
  void rejectsUnsafeDocumentsWithoutDirtyRows() throws IOException {
    KnowledgeTestSupport.Fixture fixture = KnowledgeTestSupport.fixture(temp, List.of());
    KnowledgeBase kb =
        KnowledgeTestSupport.createKnowledgeBase(fixture.backend(), "secure-docs", null);

    Path unsupported = KnowledgeTestSupport.write(temp, "script.exe", "MZ");
    assertRejected(fixture, kb, unsupported, KnowledgeErrorCode.UNSUPPORTED_DOCUMENT_TYPE);

    Path badEncoding =
        KnowledgeTestSupport.writeBytes(temp, "bad-utf8.txt", new byte[] {(byte) 0xc3, 0x28});
    assertRejected(fixture, kb, badEncoding, KnowledgeErrorCode.INVALID_DOCUMENT_ENCODING);

    Path badJson = KnowledgeTestSupport.write(temp, "broken.json", "{not-json");
    assertRejected(fixture, kb, badJson, KnowledgeErrorCode.DOCUMENT_REJECTED);

    Path encrypted = KnowledgeTestSupport.writeEncryptedPdf(temp, "locked.pdf");
    assertRejected(fixture, kb, encrypted, KnowledgeErrorCode.ENCRYPTED_PDF);

    Path outside = Files.createTempDirectory("knowledge-outside");
    Path traversed = KnowledgeTestSupport.write(outside, "outside.md", "# Outside\nsecret");
    assertRejected(fixture, kb, traversed, KnowledgeErrorCode.PATH_TRAVERSAL);

    Path symlink = temp.resolve("link.md");
    try {
      Files.createSymbolicLink(symlink, traversed);
      assertRejected(fixture, kb, symlink, KnowledgeErrorCode.SYMLINK_ESCAPE);
    } catch (UnsupportedOperationException | IOException unsupportedSymlink) {
      // 某些文件系统不允许符号链接；其余安全样本仍然覆盖路径边界。
    }

    DocumentSecurityValidator tiny = new DocumentSecurityValidator(temp, 32);
    Path oversized = KnowledgeTestSupport.write(temp, "large.txt", "x".repeat(64));
    assertThatThrownBy(() -> tiny.validate(oversized))
        .isInstanceOfSatisfying(
            KnowledgeException.class,
            error -> assertThat(error.code()).isEqualTo(KnowledgeErrorCode.DOCUMENT_TOO_LARGE));

    assertThat(fixture.store().listDocuments(kb.id())).isEmpty();
    assertThat(fixture.store().activeGeneration(kb.id())).isEmpty();
  }

  private static KnowledgeIngestResult ingest(
      KnowledgeTestSupport.Fixture fixture, KnowledgeBase kb, Path source) {
    KnowledgeIngestResult result = fixture.backend().ingest(kb.id(), source);
    KnowledgeGeneration generation = fixture.pipeline().awaitGeneration(result.generationId());
    assertThat(generation.status()).isEqualTo(KnowledgeGenerationStatus.ACTIVE);
    return result;
  }

  private static void assertRejected(
      KnowledgeTestSupport.Fixture fixture,
      KnowledgeBase kb,
      Path source,
      KnowledgeErrorCode expected) {
    assertThatThrownBy(() -> fixture.backend().ingest(kb.id(), source))
        .isInstanceOfSatisfying(
            KnowledgeException.class, error -> assertThat(error.code()).isEqualTo(expected));
  }
}
