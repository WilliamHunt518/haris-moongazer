#pragma once

#include "CoreMinimal.h"

class FJsonObject;
class UMaterialInstanceDynamic;

/**
 * What makes the picture of a drone's camera less perfect than the window: `camera` in the scenario (docs/companion.md).
 * Each from 0, for none, to 1. The same for scans and live views; the drawing is Sensor in Tools/make_look.py.
 * Command line, for when the scenario doesn't say: -Noise= -Blur= -Distortion= -Vignette= -Exposure=
 */
struct FOptics
{
	float Noise = 0.3f;      // of the sensor, more in the dark
	float Blur = 0.5f;       // from the drone's movement while the shutter is open, longer in the dark
	float Distortion = 0.1f; // straight lines near the edge bend outwards
	float Vignette = 0.3f;   // darker corners
	float Exposure = 0.5f;   // how far a live view gets lighter or darker by itself, with some delay

	/** The command line's, or those above, with what this block says instead. */
	static FOptics Read(const TSharedPtr<FJsonObject>* Block);

	/** Where a point of the perfect picture (0 to 1, from the top left) comes out in this camera's. */
	FVector2D Through(const FVector2D& Point, double Aspect) const;
	double Bend() const { return 0.15 * Distortion; }

	/** How long the shutter is open, in seconds. */
	double Open(double Dark) const { return Blur * FMath::Lerp(1 / 30.0, 1 / 8.0, Dark); }

	/** Going in cm/s, Turning in degrees a second, Dark from 0 by day to 1 at night, Field in degrees across. */
	void Put(UMaterialInstanceDynamic* On, const FRotator& Way, const FVector& Going, double Turning, double Dark, double Field, double Aspect, float Seed) const;
};
