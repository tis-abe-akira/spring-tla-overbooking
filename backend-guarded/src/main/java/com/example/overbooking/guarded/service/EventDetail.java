package com.example.overbooking.guarded.service;

import com.example.overbooking.guarded.domain.EventState;
import com.example.overbooking.guarded.domain.ReservationRecord;
import java.util.List;

public record EventDetail(EventState event, List<ReservationRecord> reservations) {}
