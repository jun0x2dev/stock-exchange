package com.exchange.engine.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.exchange.engine.EngineCommand;
import com.exchange.engine.EngineEvent;
import com.exchange.engine.EngineResult;
import com.exchange.engine.Side;

import tools.jackson.databind.json.JsonMapper;

/** 엔진은 기동할 때 명령 토픽을 처음부터 다시 읽으므로, 예전 형식의 명령도 같은 뜻으로 읽혀야 한다. */
class MessageFormatTest {

	// 엔진과 같은 설정의 변환기.
	private final JsonMapper mapper = EngineRunner.MAPPER;

	@Test
	@DisplayName("시장가 표시가 없던 예전 명령은 지정가로 읽는다")
	void readsOldCommandAsLimit() {
		String old = """
			{"commandId":7,"type":"PLACE","symbol":"900010","orderId":3,"accountId":5,"side":"BUY","price":71000,"quantity":2}
			""";
		EngineCommand command = mapper.readValue(old, EngineCommand.class);
		assertThat(command).isEqualTo(new EngineCommand(7, EngineCommand.Type.PLACE, "900010", 3, 5, Side.BUY, 71_000, 2,
			null));
		assertThat(command.immediateOrCancel()).isFalse();
	}

	@Test
	@DisplayName("정정 명령과 정정 결과는 보낸 그대로 읽힌다")
	void roundTripsAmend() {
		EngineCommand amend = new EngineCommand(8, EngineCommand.Type.AMEND, "900010", 3, 5, Side.BUY, 70_900, 1, false);
		assertThat(mapper.readValue(mapper.writeValueAsString(amend), EngineCommand.class)).isEqualTo(amend);
		EngineResult result = EngineResult.of(amend, List.of(new EngineEvent.Amended(9, 3, 70_900, 1),
			new EngineEvent.AmendRejected(10, 4)));
		assertThat(mapper.readValue(mapper.writeValueAsString(result), EngineResult.class).toEngineEvents())
			.containsExactly(new EngineEvent.Amended(9, 3, 70_900, 1), new EngineEvent.AmendRejected(10, 4));
	}
}
