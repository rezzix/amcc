-- SQLite. Ids are UUIDs and dates are UTC 'YYYY-MM-DD HH:MM:SS', both stored as text.
create table users (
  id text primary key,
  email text not null unique check (email = lower(email)),
  display_name text not null,
  role text not null check (role in ('ADMIN','COLLEAGUE')),
  status text not null default 'INVITED' check (status in ('INVITED','ACTIVE','DISABLED')),
  password_hash text,
  session_version int not null default 0,
  totp_secret text,
  totp_enabled boolean not null default false,
  totp_last_step bigint not null default 0,
  failed_logins int not null default 0,
  locked_until text,
  created_at text not null default (datetime('now'))
);

create table tokens (
  hash text primary key,
  user_id text not null references users on delete cascade,
  created_at text not null default (datetime('now')),
  expires_at text not null,
  used_at text
);
create index tokens_user_id on tokens(user_id);

create table cases (
  id text primary key,
  owner_id text not null references users,
  code text not null check (code glob '[A-Z][A-Z][A-Z][A-Z]'),
  status text not null default 'DRAFT' check (status in ('DRAFT','SUBMITTED','MORE_INFO','ANSWERED','CLOSED')),
  priority text not null default 'NORMAL' check (priority in ('LOW','NORMAL','HIGH')),
  age_years int check (age_years between 0 and 120),
  sex text check (sex in ('F','M','N')),
  reason text not null default '',
  question text not null default '',
  clinical text not null default '{}',
  answer text,
  answer_draft text,
  owner_unread boolean not null default false,
  admin_unread boolean not null default false,
  created_at text not null default (datetime('now')),
  updated_at text not null default (datetime('now')),
  submitted_at text,
  answered_at text,
  closed_at text,
  unique (owner_id, code)
);
create index cases_status on cases(status);

create table attachments (
  id text primary key,
  case_id text not null references cases on delete cascade,
  content_type text not null,
  size int not null,
  data blob not null,
  created_at text not null default (datetime('now'))
);
create index attachments_case_id on attachments(case_id);

create table messages (
  id text primary key,
  case_id text not null references cases on delete cascade,
  author_id text not null references users,
  body text not null,
  created_at text not null default (datetime('now'))
);
create index messages_case_id on messages(case_id);

create table ai_summaries (
  case_id text primary key references cases on delete cascade,
  status text not null check (status in ('PENDING','DONE','FAILED')),
  run text not null,
  content text,
  model text,
  updated_at text not null default (datetime('now'))
);

create table settings (
  id int primary key default 1 check (id = 1),
  response_time text not null,
  retention_days int not null check (retention_days >= 0)
);
insert into settings values (1, 'Réponse habituelle sous 7 jours, le week-end.', 0);

-- case_id has no foreign key on purpose: the log must survive case deletion.
create table audit_log (
  id integer primary key autoincrement,
  at text not null default (datetime('now')),
  user_id text references users,
  action text not null,
  case_id text,
  detail text
);
