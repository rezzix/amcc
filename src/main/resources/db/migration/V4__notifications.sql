-- Phones and browsers that accepted notifications.
create table push_subscriptions (
  id text primary key,
  user_id text not null references users on delete cascade,
  endpoint text not null unique,
  p256dh text not null,
  auth text not null,
  created_at text not null default (datetime('now'))
);
create index push_subscriptions_user_id on push_subscriptions(user_id);

-- Identifies this server to the push services. Generated on first use; changing it ends all subscriptions.
create table push_key (
  id int primary key default 1 check (id = 1),
  public_key text not null,
  private_key text not null
);

-- Summary email to the specialist. Day: 1 = Monday, used when weekly. Time: Morocco.
alter table settings add column digest_frequency text not null default 'DAILY' check (digest_frequency in ('DAILY','WEEKLY'));
alter table settings add column digest_day int not null default 6 check (digest_day between 1 and 7);
alter table settings add column digest_time text not null default '18:00';
alter table settings add column digest_last_sent text not null default '2000-01-01 00:00:00';
update settings set digest_last_sent = datetime('now');
