export interface RouteInterval {
  min: number;
  max: number;
}
export interface LaneReservation extends RouteInterval {
  edgeId: string;
  lane: number;
}

export interface CorridorReservation extends LaneReservation {
  side: 'left' | 'right' | 'top' | 'bottom';
  coordinate: number;
}

export function laneHasConflict(
  reservations: LaneReservation[],
  lane: number,
  interval: RouteInterval,
  clearance: number,
): boolean {
  return reservations.some((reservation) => (
    reservation.lane === lane
    && interval.min < reservation.max + clearance
    && reservation.min < interval.max + clearance
  ));
}

export function allocateReusableLane(
  reservations: LaneReservation[],
  interval: RouteInterval,
  clearance: number,
): number {
  let lane = 0;
  while (laneHasConflict(reservations, lane, interval, clearance)) {
    lane += 1;
  }
  return lane;
}

export function corridorHasConflict(
  reservations: CorridorReservation[],
  side: CorridorReservation['side'],
  coordinate: number,
  interval: RouteInterval,
  clearance: number,
): boolean {
  return reservations.some((reservation) => (
    reservation.side === side
    && Math.abs(reservation.coordinate - coordinate) < clearance
    && interval.min < reservation.max + clearance
    && reservation.min < interval.max + clearance
  ));
}
