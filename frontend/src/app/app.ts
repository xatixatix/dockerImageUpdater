import { Component, OnDestroy, OnInit, computed, inject, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Settings } from './settings/settings';
import { SettingsUiService } from './settings-ui.service';

interface ContainerItem {
  id: string;
  name: string;
  image: string;
  currentTag: string;
  currentDigest: string | null;
  newestTag: string | null;
  newestDigest: string | null;
  updateStatus: 'UP_TO_DATE' | 'UPDATE_AVAILABLE' | 'SAME_VERSION_NEW_BUILD' | 'NOT_IN_REGISTRY' | 'UNKNOWN';
  status: string;
  ports: string;
  createdAt: string;
  registryNote: string | null;
}

interface ContainerResponse {
  containers: ContainerItem[];
  checkedAt: string;
  source: string;
  message: string | null;
}

@Component({
  selector: 'app-root',
  standalone: true,
  templateUrl: './app.html',
  styleUrl: './app.css',
  imports: [Settings]
})
export class App implements OnInit, OnDestroy {
  protected readonly containers = signal<ContainerItem[]>([]);
  protected readonly loading = signal(false);
  protected readonly checking = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly checkMessage = signal<string | null>(null);
  protected readonly checkError = signal<string | null>(null);
  protected readonly lastUpdated = signal<string>('—');
  protected readonly source = signal<string>('live');
  protected readonly ui = inject(SettingsUiService);

  protected readonly updateCount = computed(() =>
    this.containers().filter(container => container.updateStatus === 'UPDATE_AVAILABLE').length
  );
  protected readonly upToDateCount = computed(() =>
    this.containers().filter(container =>
            container.updateStatus === 'UP_TO_DATE'
                    || container.updateStatus === 'SAME_VERSION_NEW_BUILD'
    ).length
  );

  protected readonly unknownCount = computed(() =>
    this.containers().filter(container =>
            container.updateStatus === 'UNKNOWN'
                    || container.updateStatus === 'NOT_IN_REGISTRY'
    ).length
  );

  private refreshTimer?: number;
  private requestId = 0;

  constructor(private readonly http: HttpClient) {
    document.title = 'Docker Browser Manager';
  }

  ngOnInit(): void {
    this.refresh();
    this.refreshTimer = window.setInterval(() => this.refresh(), 30_000);
  }

  ngOnDestroy(): void {
    if (this.refreshTimer !== undefined) {
      window.clearInterval(this.refreshTimer);
    }
  }

  protected openSettings(): void {
    this.ui.open();
  }

  protected closeSettings(): void {
    this.ui.close();
  }

  protected refresh(): void {
    const request = ++this.requestId;
    this.loading.set(true);

    this.http.get<ContainerResponse>('/api/containers').subscribe({
      next: response => {
        if (request !== this.requestId) {
          return;
        }
        this.containers.set(response.containers ?? []);
        this.source.set(response.source ?? 'live');
        this.lastUpdated.set(new Date().toLocaleTimeString());
        this.error.set(null);
        this.loading.set(false);
      },
      error: (err: HttpErrorResponse) => {
        if (request !== this.requestId) {
          return;
        }
        this.loading.set(false);
        this.error.set(this.errorMessage(err));
      }
    });
  }

  protected checkForUpdates(): void {
    if (this.checking()) {
      return;
    }
    this.checking.set(true);
    this.checkMessage.set(null);
    this.checkError.set(null);

    this.http.post<ContainerResponse>('/api/containers/check', null).subscribe({
      next: response => {
        this.containers.set(response.containers ?? []);
        this.source.set(response.source ?? 'live');
        this.lastUpdated.set(new Date().toLocaleTimeString());
        this.error.set(null);
        this.checkMessage.set(`Manual check complete at ${new Date().toLocaleTimeString()}.`);
        this.checking.set(false);
      },
      error: (err: HttpErrorResponse) => {
        this.checking.set(false);
        this.checkError.set(this.errorMessage(err));
      }
    });
  }

  protected label(status: ContainerItem['updateStatus']): string {
    switch (status) {
          case 'UPDATE_AVAILABLE':
            return 'Update available';
          case 'SAME_VERSION_NEW_BUILD':
            return 'Same version, new build';
          case 'NOT_IN_REGISTRY':
            return 'Local image / not in registry';
          case 'UP_TO_DATE':
            return 'Up to date';
          default:
            return 'Unknown';
        }
  }

  protected statusClass(status: ContainerItem['updateStatus']): string {
    switch (status) {
          case 'UPDATE_AVAILABLE':
            return 'update-available';
          case 'SAME_VERSION_NEW_BUILD':
            return 'same-version';
          case 'NOT_IN_REGISTRY':
            return 'not-in-registry';
          case 'UP_TO_DATE':
            return 'up-to-date';
          default:
            return 'unknown';
        }
  }

  protected sourceLabel(): string {
    return this.source() === 'cache' ? 'Cached' : 'Live';
  }

  private errorMessage(err: HttpErrorResponse): string {
    const backendMessage = err.error?.message;
    if (typeof backendMessage === 'string' && backendMessage.length > 0) {
      return backendMessage;
    }
    if (err.status === 0) {
      return 'Could not reach the backend. Is Spring Boot running on port 8090?';
    }
    return `Request failed with status ${err.status}.`;
  }
}