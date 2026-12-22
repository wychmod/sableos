package com.sableos.web.api.dto;

/** 调试检索请求。 */
public record KnowledgeSearchRequest(String query, Integer topK) {}
