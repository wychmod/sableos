package com.sableos.web.api.dto;

/** 提交答复 / 批准 / 拒绝。decision 取 ANSWER / APPROVE / DENY。 */
public record InteractionRespondRequest(
    String decision, String selectedOption, String answerText, String note) {}
