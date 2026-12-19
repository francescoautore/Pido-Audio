package it.frenk.audioordine;

final class AudioDecision {
    private float musicTotal;
    private float voiceTotal;
    private int windows;

    void add(float[] scores) {
        float voice = max(scores, 0, 23);
        float instrument = max(scores, 133, 276);
        float singing = max(scores, 24, 32);
        float music = Math.max(scores[132], Math.max(instrument * .91f, singing * .87f));
        musicTotal += music;
        voiceTotal += voice;
        windows++;
    }

    boolean music() {
        return musicTotal > voiceTotal && musicTotal >= windows * .1f;
    }

    boolean uncertain() {
        return windows == 0 || Math.max(musicTotal, voiceTotal) < windows * .25f
                || Math.abs(musicTotal - voiceTotal) < windows * .12f;
    }

    private float max(float[] values, int first, int last) {
        float result = 0;
        for (int i = first; i <= last; i++) result = Math.max(result, values[i]);
        return result;
    }
}
