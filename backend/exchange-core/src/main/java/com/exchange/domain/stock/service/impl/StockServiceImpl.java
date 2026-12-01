package com.exchange.domain.stock.service.impl;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.exchange.domain.stock.dto.StockResponse;
import com.exchange.domain.stock.entity.Stock;
import com.exchange.domain.stock.exception.StockException;
import com.exchange.domain.stock.repository.StockRepository;
import com.exchange.domain.stock.service.StockService;
import com.exchange.global.error.ErrorCode;


/** 종목 서비스 구현. */
@Service
@Transactional(readOnly = true)
public class StockServiceImpl implements StockService {

	private final StockRepository stockRepository;
	private final BigDecimal feeRate;

	/** 저장소와 수수료율을 받는다. */
	public StockServiceImpl(StockRepository stockRepository, @Value("${exchange.fee.rate}") BigDecimal feeRate) {
		this.stockRepository = stockRepository;
		this.feeRate = feeRate;
	}

	@Override
	public List<StockResponse> findAll() {
		return stockRepository.findAllWithPrice().stream().map(row -> StockResponse.of(row, feeRate)).toList();
	}

	@Override
	public Stock get(String symbol) {
		return stockRepository.findById(symbol)
			.orElseThrow(() -> new StockException(ErrorCode.STOCK_NOT_FOUND));
	}

	@Override
	@Transactional
	public void halt(String symbol, int partition, long offset) {
		stockRepository.halt(symbol, partition, offset);
	}

	@Override
	public Set<String> findHalted() {
		return stockRepository.findHaltedSymbols();
	}

	@Override
	public Map<Integer, Long> findResumeOffsets() {
		return stockRepository.findResuming().stream()
			.collect(Collectors.toMap(Stock::getHaltPartition, Stock::getHaltOffset, Math::min));
	}
}
