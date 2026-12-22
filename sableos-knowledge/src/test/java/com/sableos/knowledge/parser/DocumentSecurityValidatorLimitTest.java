package com.sableos.knowledge.parser;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sableos.core.knowledge.KnowledgeErrorCode;
import com.sableos.core.knowledge.KnowledgeException;
import java.util.Arrays;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 20 MiB 知识库文档契约必须在 multipart 层放行后由应用层精确执行。 */
class DocumentSecurityValidatorLimitTest {

  @Test
  @DisplayName("恰好 20 MiB 文档通过，超过 1 字节拒绝")
  void exactTwentyMebibyteContract() {
    DocumentSecurityValidator validator = new DocumentSecurityValidator();
    byte[] exactlyTwentyMib = new byte[(int) DocumentSecurityValidator.DEFAULT_MAX_FILE_BYTES];
    java.util.Arrays.fill(exactlyTwentyMib, (byte) 'a');

    ValidatedDocument accepted = validator.validateUpload("limit.md", exactlyTwentyMib);
    assertThat(accepted.sizeBytes()).isEqualTo(DocumentSecurityValidator.DEFAULT_MAX_FILE_BYTES);

    byte[] oneByteOver = Arrays.copyOf(exactlyTwentyMib, exactlyTwentyMib.length + 1);
    oneByteOver[oneByteOver.length - 1] = (byte) 'b';
    assertThatThrownBy(() -> validator.validateUpload("too-large.md", oneByteOver))
        .isInstanceOfSatisfying(
            KnowledgeException.class,
            error -> assertThat(error.code()).isEqualTo(KnowledgeErrorCode.DOCUMENT_TOO_LARGE));
  }
}
