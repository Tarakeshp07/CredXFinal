import { Injectable } from '@angular/core';
import { HttpClient, HttpParams } from '@angular/common/http';
import { Observable } from 'rxjs';
import { environment } from '../../../environments/environment';
import { PageResponse } from '../models/page.model';
import {
  DriverAvailabilityRequest,
  DriverLocationUpdateRequest,
  DriverProfile,
  DriverStatus
} from '../models/driver.model';
import { DriverEarnings } from '../models/earnings.model';

@Injectable({ providedIn: 'root' })
export class DriverService {
  private readonly baseUrl = `${environment.apiBaseUrl}/drivers`;

  constructor(private http: HttpClient) {}

  listDrivers(page: number, size: number, status?: DriverStatus | null): Observable<PageResponse<DriverProfile>> {
    let params = new HttpParams().set('page', page).set('size', size);
    if (status) {
      params = params.set('status', status);
    }
    return this.http.get<PageResponse<DriverProfile>>(this.baseUrl, { params });
  }

  getDriver(id: number): Observable<DriverProfile> {
    return this.http.get<DriverProfile>(`${this.baseUrl}/${id}`);
  }

  getMyDriverProfile(): Observable<DriverProfile> {
    return this.http.get<DriverProfile>(`${this.baseUrl}/me`);
  }

  updateAvailability(request: DriverAvailabilityRequest): Observable<DriverProfile> {
    return this.http.patch<DriverProfile>(`${this.baseUrl}/me/availability`, request);
  }

  updateLocation(request: DriverLocationUpdateRequest): Observable<DriverProfile> {
    return this.http.patch<DriverProfile>(`${this.baseUrl}/me/location`, request);
  }

  /**
   * Earnings for a driver. Omitting the range lets the server apply its default
   * (last 30 days) rather than duplicating that policy on the client.
   */
  getEarnings(id: number, from?: string, to?: string): Observable<DriverEarnings> {
    let params = new HttpParams();
    if (from) {
      params = params.set('from', from);
    }
    if (to) {
      params = params.set('to', to);
    }
    return this.http.get<DriverEarnings>(`${this.baseUrl}/${id}/earnings`, { params });
  }
}
