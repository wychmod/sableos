package com.sableos.boot.knowledge;

import com.sableos.core.knowledge.ChunkStore;
import com.sableos.core.profile.ProfileRegistry;
import com.sableos.knowledge.EmbeddingProviderRegistry;
import com.sableos.knowledge.KnowledgeTools;
import com.sableos.knowledge.LocalKnowledgeBackend;
import com.sableos.knowledge.MarkdownAwareChunker;
import com.sableos.knowledge.ProfileKnowledgeBindingServiceImpl;
import com.sableos.knowledge.TwoStageIndexPipeline;
import com.sableos.knowledge.parser.DocumentParser;
import com.sableos.knowledge.parser.DocumentSecurityValidator;
import com.sableos.storage.knowledge.JdbcKnowledgeChunkStore;
import com.sableos.storage.knowledge.KnowledgeBaseRepository;
import com.sableos.storage.knowledge.KnowledgeChunkRepository;
import com.sableos.storage.knowledge.KnowledgeDocumentRepository;
import com.sableos.storage.knowledge.KnowledgeEmbeddingRepository;
import com.sableos.storage.knowledge.KnowledgeGenerationRepository;
import com.sableos.storage.knowledge.VectorIndexExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/** 知识库装配：显式 provider 映射、双方言存储适配器、两段式管线、绑定与只读检索工具。 */
@Configuration
@EnableConfigurationProperties({EmbeddingProperties.class, KnowledgeProperties.class})
public class KnowledgeConfiguration {

  @Bean
  public EmbeddingProviderRegistry embeddingProviderRegistry(EmbeddingProperties properties) {
    return new EmbeddingProviderRegistry(
        properties.enabled(), properties.defaultProvider(), properties.toDefinitions());
  }

  @Bean
  public JdbcKnowledgeChunkStore knowledgeChunkStore(
      KnowledgeBaseRepository knowledgeBases,
      KnowledgeGenerationRepository generations,
      KnowledgeDocumentRepository documents,
      KnowledgeChunkRepository chunks,
      KnowledgeEmbeddingRepository embeddings,
      JdbcTemplate jdbcTemplate,
      ObjectProvider<VectorIndexExtension> vectorExtension) {
    return new JdbcKnowledgeChunkStore(
        knowledgeBases,
        generations,
        documents,
        chunks,
        embeddings,
        jdbcTemplate,
        vectorExtension.getIfAvailable());
  }

  @Bean
  public DocumentSecurityValidator knowledgeDocumentSecurityValidator(
      KnowledgeProperties properties, @Value("${workspace.root:.sableos}") String workspaceRoot) {
    return new DocumentSecurityValidator(
        properties.resolveImportRoot(workspaceRoot), properties.maxFileBytes());
  }

  @Bean
  public DocumentParser knowledgeDocumentParser() {
    return new DocumentParser();
  }

  @Bean
  public MarkdownAwareChunker markdownAwareChunker(KnowledgeProperties properties) {
    return new MarkdownAwareChunker(
        properties.defaultChunkSize(), properties.defaultChunkOverlap());
  }

  @Bean
  public TwoStageIndexPipeline twoStageIndexPipeline(
      ChunkStore chunkStore,
      EmbeddingProviderRegistry embeddings,
      DocumentSecurityValidator validator,
      DocumentParser parser,
      KnowledgeProperties properties) {
    return new TwoStageIndexPipeline(
        chunkStore, embeddings, validator, parser, properties.pipelineOptions());
  }

  @Bean
  public LocalKnowledgeBackend localKnowledgeBackend(
      ChunkStore chunkStore,
      TwoStageIndexPipeline pipeline,
      EmbeddingProviderRegistry embeddings,
      KnowledgeProperties properties) {
    return new LocalKnowledgeBackend(
        chunkStore,
        pipeline,
        embeddings,
        properties.retrievalOptions(),
        properties.defaultChunkSize(),
        properties.defaultChunkOverlap());
  }

  @Bean
  public ProfileKnowledgeBindingServiceImpl profileKnowledgeBindingService(
      ObjectProvider<ProfileRegistry> profiles, ChunkStore chunkStore) {
    return new ProfileKnowledgeBindingServiceImpl(profiles::getObject, chunkStore);
  }

  @Bean
  public KnowledgeBindingStartupValidator knowledgeBindingStartupValidator(
      ProfileKnowledgeBindingServiceImpl bindings, KnowledgeProperties properties) {
    return new KnowledgeBindingStartupValidator(bindings, properties.validateBindingsOnStartup());
  }

  @Bean
  public KnowledgeTools knowledgeTools(
      LocalKnowledgeBackend backend,
      ProfileKnowledgeBindingServiceImpl bindings,
      KnowledgeProperties properties) {
    return new KnowledgeTools(backend, bindings, properties.defaultTopK(), properties.maxTopK());
  }
}
