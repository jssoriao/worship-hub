ALTER TABLE "songs" ADD COLUMN "audio_id" text;--> statement-breakpoint
CREATE INDEX "songs_audio_id_idx" ON "songs" USING btree ("audio_id");