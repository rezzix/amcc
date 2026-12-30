-- The specialist's own patients (disease registers). Separate from cases: colleagues and the AI never see them.
create table patients (
  id text primary key,
  code text not null unique,
  number int not null,
  disease text not null check (disease in ('CROHN','RCH')),
  sex text check (sex in ('F','M')),
  birth_year int check (birth_year between 1900 and 2200),
  data text not null default '{}',
  search text not null default '',
  to_check boolean not null default false,
  import_note text not null default '',
  created_at text not null default (datetime('now')),
  updated_at text not null default (datetime('now'))
);

create table patient_notes (
  id text primary key,
  patient_id text not null references patients on delete cascade,
  day text not null,
  body text not null,
  created_at text not null default (datetime('now'))
);
create index patient_notes_patient_id on patient_notes(patient_id);
