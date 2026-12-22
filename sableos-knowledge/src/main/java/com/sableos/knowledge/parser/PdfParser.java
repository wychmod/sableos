package com.sableos.knowledge.parser;

import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;

/** PDF 文本抽取：拒绝加密 PDF，页数/总字符数双重上限防解压炸弹。 */
public final class PdfParser implements KnowledgeParser {

  private static final int MAX_PAGES = 1_000;
  private static final int MAX_TEXT_CHARS = 20_000_000;

  @Override
  public DocumentKind kind() {
    return DocumentKind.PDF;
  }

  @Override
  public ParsedDocument parse(ValidatedDocument document) {
    try (PDDocument pdf = Loader.loadPDF(document.copyBytes())) {
      if (pdf.isEncrypted()) {
        throw new KnowledgeException(KnowledgeErrorCode.ENCRYPTED_PDF, "不支持加密 PDF，请先解密后再导入");
      }
      if (pdf.getNumberOfPages() > MAX_PAGES) {
        throw new KnowledgeException(
            KnowledgeErrorCode.PDF_LIMIT_EXCEEDED,
            "PDF 页数超过上限 " + MAX_PAGES + "：" + pdf.getNumberOfPages());
      }
      StringBuilder text = new StringBuilder();
      List<PageBoundary> pages = new ArrayList<>();
      PDFTextStripper stripper = new PDFTextStripper();
      for (int page = 1; page <= pdf.getNumberOfPages(); page++) {
        pages.add(new PageBoundary(page, text.length()));
        stripper.setStartPage(page);
        stripper.setEndPage(page);
        String pageText = stripper.getText(pdf);
        if (text.length() + pageText.length() > MAX_TEXT_CHARS) {
          throw new KnowledgeException(
              KnowledgeErrorCode.PDF_LIMIT_EXCEEDED, "PDF 抽取文本超过上限 " + MAX_TEXT_CHARS + " 字符");
        }
        text.append(pageText);
        if (!pageText.endsWith("\n")) {
          text.append('\n');
        }
      }
      if (text.toString().isBlank()) {
        throw new KnowledgeException(KnowledgeErrorCode.DOCUMENT_REJECTED, "PDF 未抽取到正文");
      }
      return new ParsedDocument(
          document.fileName(), DocumentKind.PDF.contentType(), text.toString(), pages);
    } catch (InvalidPasswordException encrypted) {
      throw new KnowledgeException(
          KnowledgeErrorCode.ENCRYPTED_PDF, "不支持加密 PDF，请先解密后再导入", false, encrypted);
    } catch (IOException error) {
      throw new KnowledgeException(KnowledgeErrorCode.DOCUMENT_REJECTED, "PDF 解析失败", false, error);
    }
  }
}
