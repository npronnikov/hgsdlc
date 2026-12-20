export interface ProjectWebhookSettings {
  outbound_enabled: boolean;
}

export interface ProjectOutboundWebhook {
  id: string;
  name: string;
  display_name: string;
  event: string;
  method: string;
  url: string;
  header_name: string;
  token_masked: boolean;
  paused_deliveries_count: number;
  created_at: string;
}

export interface OutboundHookFormValues {
  name: string;
  display_name: string;
  event: string;
  method: string;
  url: string;
  header_name?: string;
  token?: string;
}
