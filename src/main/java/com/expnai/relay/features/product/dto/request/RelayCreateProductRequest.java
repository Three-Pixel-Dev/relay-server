package com.expnai.relay.features.product.dto.request;

import java.util.List;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class RelayCreateProductRequest {
	private String name;
	private String input;
	private String mode;
	private Boolean forElse;
	private String client;
	private String partnerId;
	private List<RelaySourceInputDto> sources;
	private Integer pendingFilesCount;
	@JsonDeserialize(using = StringOrNumberIdDeserializer.class)
	private Long copySourcesFromProductId;
	private List<String> copySourceIds;

	/**
	 * Accepts a JSON number or a JSON string (the web app sends string ids) for a Long id.
	 */
	public static class StringOrNumberIdDeserializer extends StdDeserializer<Long> {
		public StringOrNumberIdDeserializer() {
			super(Long.class);
		}

		@Override
		public Long deserialize(JsonParser parser, DeserializationContext context) throws java.io.IOException {
			JsonNode node = parser.getCodec().readTree(parser);
			if (node == null || node.isNull()) {
				return null;
			}
			if (node.isNumber()) {
				return node.longValue();
			}
			String text = node.asText();
			if (text == null || text.isBlank()) {
				return null;
			}
			try {
				return Long.parseLong(text.trim());
			}
			catch (NumberFormatException e) {
				throw context.weirdStringException(text, Long.class, "Expected a numeric id");
			}
		}
	}
}

