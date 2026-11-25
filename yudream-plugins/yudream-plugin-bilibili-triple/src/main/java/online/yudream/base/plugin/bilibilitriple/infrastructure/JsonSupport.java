package online.yudream.base.plugin.bilibilitriple.infrastructure;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
public final class JsonSupport { private final ObjectMapper mapper; public JsonSupport(ObjectMapper mapper){this.mapper=mapper;} public JsonNode readTree(String text){try{return mapper.readTree(text);}catch(Exception e){throw new IllegalArgumentException("请求体无效");}} public String write(Object value){try{return mapper.writeValueAsString(value);}catch(Exception e){throw new IllegalStateException(e.getMessage(),e);}} }
