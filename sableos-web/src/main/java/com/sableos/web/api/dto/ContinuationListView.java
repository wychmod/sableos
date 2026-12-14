package com.sableos.web.api.dto;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.List;

/** 054：按父会话列出的可续派子会话集合。 */
@SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "items 为不可变列表，记录只读展示。")
public record ContinuationListView(
    String parentSessionId, int count, List<ContinuationViewDto> items) {}
