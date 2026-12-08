# Audio Lab Specification
Separates Playback ANC (hardware-only), Microphone Noise Suppression (ENC), Acoustic Echo Cancellation (AEC), Experimental Transparency, and Normal Playback.
Android Path A (`SoftwarePcmProcessor`) maintains `-1.0 dBTP` ceiling with `0..+64.0 dB` requested gain and `20 / 36 / 48 dB` warning tiers.
