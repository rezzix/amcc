-- More disease registers: the list now lives in PatientForm.java, so the check on "disease" goes.
-- Notes are copied first: dropping "patients" would delete them through the cascade.
create table patients_new (
  id text primary key,
  code text not null unique,
  number int not null,
  disease text not null,
  sex text check (sex in ('F','M')),
  birth_year int check (birth_year between 1900 and 2200),
  data text not null default '{}',
  search text not null default '',
  to_check boolean not null default false,
  import_note text not null default '',
  created_at text not null default (datetime('now')),
  updated_at text not null default (datetime('now'))
);
insert into patients_new(id, code, number, disease, sex, birth_year, data, search, to_check, import_note, created_at, updated_at)
  select id, code, number, disease, sex, birth_year, data, search, to_check, import_note, created_at, updated_at from patients order by rowid;

create table patient_notes_new (
  id text primary key,
  patient_id text not null references patients_new on delete cascade,
  day text not null,
  body text not null,
  created_at text not null default (datetime('now'))
);
insert into patient_notes_new(id, patient_id, day, body, created_at)
  select id, patient_id, day, body, created_at from patient_notes order by rowid;

drop table patient_notes;
drop table patients;
alter table patients_new rename to patients;
alter table patient_notes_new rename to patient_notes;
create index patient_notes_patient_id on patient_notes(patient_id);
create index patients_disease_number on patients(disease, number);
