-- Protection against flooding, editable in Administration > Réglages.
alter table settings add column max_pending_per_colleague int not null default 3;
alter table settings add column max_pending_total int not null default 20;
