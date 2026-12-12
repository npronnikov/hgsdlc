export interface SystemAlert {
  close(): void;
}

export interface SystemNotifications {
  permission(request: boolean): Promise<NotificationPermission>;
  show(title: string, body: string, onClick: () => void): Promise<SystemAlert>;
  setBadge(count: number): Promise<void>;
}

/** Hosts opt in to server selection and inbox notifications independently. */
export interface ClientHost {
  fetch(url: string, options?: RequestInit): Promise<Response>;
  defaultServer?: string;
  notifications?: SystemNotifications;
}
