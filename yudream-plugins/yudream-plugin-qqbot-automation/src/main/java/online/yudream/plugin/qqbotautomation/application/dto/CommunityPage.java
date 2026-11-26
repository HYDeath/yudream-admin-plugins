package online.yudream.plugin.qqbotautomation.application.dto;

import java.util.List;

public record CommunityPage<T>(List<T> records, long total, int page, int size) { }
