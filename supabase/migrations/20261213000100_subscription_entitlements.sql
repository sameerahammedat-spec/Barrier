-- Barrier subscription entitlements.
-- Client roles intentionally receive no table policies; only trusted Edge Functions
-- using the service role may read or write purchase tokens and entitlement state.

create table if not exists public.subscription_entitlements (
    user_id uuid primary key references auth.users(id) on delete cascade,
    product_id text not null,
    purchase_token text not null,
    purchase_token_sha256 text not null unique,
    subscription_state text not null check (
        subscription_state in (
            'ACTIVE',
            'CANCELED_BUT_VALID',
            'GRACE_PERIOD',
            'ON_HOLD',
            'PAUSED',
            'EXPIRED',
            'REVOKED',
            'PENDING'
        )
    ),
    expires_at timestamptz,
    auto_renew_enabled boolean not null default false,
    verified_at timestamptz not null,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);

create index if not exists idx_subscription_entitlements_expiry
    on public.subscription_entitlements (expires_at);

alter table public.subscription_entitlements enable row level security;
-- No SELECT/INSERT/UPDATE/DELETE policies for anon or authenticated roles.
-- Do not add client-facing policies for purchase_token or entitlement writes.

create table if not exists public.subscription_notification_events (
    message_id text primary key,
    event_type text not null,
    purchase_token_sha256 text,
    received_at timestamptz not null default now(),
    processed_at timestamptz,
    processing_error text
);

alter table public.subscription_notification_events enable row level security;
-- This table is also server-only. Edge Functions use the service role.
