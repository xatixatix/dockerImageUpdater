import { Component, OnDestroy, OnInit, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { FormsModule } from '@angular/forms';
import { SettingsUiService } from '../settings-ui.service';

interface SettingsResponse {
  emailNotifications: boolean;
  emailAddress: string;
  smtpHost: string;
  smtpPort: number;
  smtpUsername: string;
  smtpPasswordSet: boolean;
  fromEmail: string;
}

interface SettingsForm {
  emailNotifications: boolean;
  emailAddress: string;
  smtpHost: string;
  smtpPort: number;
  smtpUsername: string;
  smtpPassword: string;
  fromEmail: string;
}

@Component({
  selector: 'app-settings',
  standalone: true,
  imports: [FormsModule],
  templateUrl: './settings.html',
  styleUrl: './settings.css'
})
export class Settings implements OnInit, OnDestroy {
  protected form: SettingsForm = this.emptyForm();
  protected passwordSet = false;
  protected originalUsername = '';
  protected loaded = signal(false);
  protected saving = signal(false);
  protected testing = signal(false);
  protected message = signal<string | null>(null);
  protected error = signal<string | null>(null);

  constructor(
    private readonly http: HttpClient,
    private readonly ui: SettingsUiService
  ) {
  }

  ngOnInit(): void {
    document.title = 'Email notifications · Docker Browser Manager';
    this.load();
  }

  ngOnDestroy(): void {
    document.title = 'Docker Browser Manager';
  }

  protected load(): void {
    this.http.get<SettingsResponse>('/api/settings').subscribe({
      next: settings => {
        this.applySettings(settings);
        this.loaded.set(true);
        this.message.set(null);
        this.error.set(null);
      },
      error: (err: HttpErrorResponse) => {
        this.loaded.set(true);
        this.error.set(this.errorMessage(err));
      }
    });
  }

  protected save(): void {
    this.message.set(null);
    this.error.set(null);

    if (!this.validate(false)) {
      return;
    }

    this.saving.set(true);
    this.http.put<SettingsResponse>('/api/settings', this.form).subscribe({
      next: settings => {
        this.saving.set(false);
        this.applySettings(settings);
        this.message.set(
          `Settings saved. Email updates are ${this.form.emailNotifications ? 'enabled' : 'disabled'}.`
        );
      },
      error: (err: HttpErrorResponse) => {
        this.saving.set(false);
        this.error.set(this.errorMessage(err));
      }
    });
  }

  protected testEmail(): void {
    this.message.set(null);
    this.error.set(null);

    if (!this.form.emailNotifications) {
      this.error.set('Enable email notifications and save your settings before sending a test.');
      return;
    }

    if (!this.validate(true)) {
      return;
    }

    this.testing.set(true);
    this.http.post<{ message: string }>('/api/settings/test', {}).subscribe({
      next: response => {
        this.testing.set(false);
        this.message.set(response.message ?? 'Test email sent.');
      },
      error: (err: HttpErrorResponse) => {
        this.testing.set(false);
        this.error.set(this.errorMessage(err));
      }
    });
  }

  protected toggleChange(): void {
    this.error.set(null);
    this.message.set(
      this.form.emailNotifications
        ? 'Turn notifications on, then save your settings.'
        : 'Email notifications are off.'
    );
  }

  protected goDashboard(): void {
    this.ui.close();
  }

  protected validate(requireTest: boolean): boolean {
    if (!this.form.emailNotifications && !requireTest) {
      return true;
    }

    if (!this.isEmail(this.form.emailAddress)) {
      this.error.set('Enter a valid email address.');
      return false;
    }

    if (!this.isEmail(this.form.fromEmail)) {
      this.error.set('Enter a valid From email address.');
      return false;
    }

    if (this.form.smtpHost.trim() === '') {
      this.error.set('Enter the SMTP server host.');
      return false;
    }

    if (this.form.smtpPort < 1 || this.form.smtpPort > 65535) {
      this.error.set('SMTP port must be between 1 and 65535.');
      return false;
    }

    const username = this.form.smtpUsername.trim();
    const passwordEntered = this.form.smtpPassword !== '';
    const usernameChanged = username !== this.originalUsername;

    if (username !== '' && !passwordEntered && (!this.passwordSet || usernameChanged)) {
      this.error.set('Enter the SMTP password. You can leave it blank only when the username and saved password are unchanged.');
      return false;
    }

    if (username === '' && this.form.smtpPassword !== '') {
      this.error.set('Enter an SMTP username when a password is set.');
      return false;
    }

    return true;
  }

  private applySettings(settings: SettingsResponse): void {
    this.form = {
      emailNotifications: settings.emailNotifications,
      emailAddress: settings.emailAddress ?? '',
      smtpHost: settings.smtpHost ?? '',
      smtpPort: settings.smtpPort,
      smtpUsername: settings.smtpUsername ?? '',
      smtpPassword: '',
      fromEmail: settings.fromEmail ?? ''
    };
    this.passwordSet = settings.smtpPasswordSet;
    this.originalUsername = this.form.smtpUsername.trim();
  }

  private emptyForm(): SettingsForm {
    return {
      emailNotifications: false,
      emailAddress: '',
      smtpHost: '',
      smtpPort: 587,
      smtpUsername: '',
      smtpPassword: '',
      fromEmail: ''
    };
  }

  private isEmail(value: string): boolean {
    return /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(value.trim());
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