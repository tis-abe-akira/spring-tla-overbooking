import { queryOptions } from '@tanstack/react-query';
import { DEFAULT_EVENT_ID, type BackendTarget } from '../lib/overbooking';
import { fetchEventDetail } from './client';

export function eventDetailQueryKey(target: BackendTarget, eventId: number = DEFAULT_EVENT_ID) {
  return ['event-detail', target, eventId] as const;
}

export function eventDetailQueryOptions(
  target: BackendTarget,
  eventId: number = DEFAULT_EVENT_ID,
) {
  return queryOptions({
    queryKey: eventDetailQueryKey(target, eventId),
    queryFn: () => fetchEventDetail(target, eventId),
    staleTime: 2_000,
    retry: false,
  });
}
