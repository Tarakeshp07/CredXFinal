export interface GeocodeResult {
  lat: number;
  lng: number;
  /** Canonical address, shown back to the rider for confirmation. */
  formattedAddress: string;
  /** Which backend provider answered; "local" means the offline gazetteer. */
  provider: string;
}
