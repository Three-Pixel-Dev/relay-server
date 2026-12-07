package com.expnai.relay.domain.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Repository;

import com.expnai.relay.common.persistence.BaseRepository;
import com.expnai.relay.domain.entity.RelaySignupOtp;

@Repository
public interface RelaySignupOtpRepository extends BaseRepository<RelaySignupOtp> {

	Optional<RelaySignupOtp> findFirstByEmailIgnoreCaseAndUsedAtIsNullOrderByCreatedAtDesc(String email);

	List<RelaySignupOtp> findByEmailIgnoreCaseAndUsedAtIsNull(String email);
}
