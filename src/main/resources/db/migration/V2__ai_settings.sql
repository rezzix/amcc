-- Paramètres de la synthèse IA, éditables dans Administration > Réglages.
-- Valeur vide '' = utiliser le prompt / modèle par défaut intégrés au jar.
alter table settings add column ai_prompt text not null default '';
alter table settings add column ai_model text not null default '';
