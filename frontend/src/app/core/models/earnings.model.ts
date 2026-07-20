export interface TripEarningLine {
  tripId: number;
  completedAt: string;
  pickupAddress: string;
  dropoffAddress: string;
  distanceKm: number | null;
  /** Null for trips completed before surge pricing shipped. */
  surgeMultiplier: number | null;
  finalFare: number | null;
}

export interface DriverEarnings {
  driverId: number;
  driverName: string;

  periodFrom: string;
  periodTo: string;

  totalGross: number;
  tripCount: number;
  commissionRate: number;
  commission: number;
  netPayout: number;

  lines: TripEarningLine[];
}
