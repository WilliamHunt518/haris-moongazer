#pragma once

#include "CoreMinimal.h"

class FJsonObject;
class UMaterialInstanceDynamic;

/** The style of a picture: `mode` in docs/companion.md, in the order that Sensor in Tools/make_look.py has them. */
enum class EStyle : uint8 { Ordinary, Thermal, ThermalBlack, Night };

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

	/** How long the shutter is open, in seconds: a hundredth of a second on a clear day and a thirtieth at night, with Blur at
	    its usual half. No longer than that, as the next of 30 pictures a second has to begin. */
	double Open(double Dark) const { return FMath::Min(1 / 30.0, 2 * Blur * FMath::Lerp(1 / 100.0, 1 / 30.0, Dark)); }

	/** One picture, and how the camera moves meanwhile. */
	struct FShot
	{
		FRotator Way;
		FVector Going = FVector::ZeroVector; // centimetres a second
		FVector Spin = FVector::ZeroVector;  // degrees a second, round each of the world's axes
		double Dark = 0;                     // outside, from 0 by day to 1 at night
		double Field = 70;                   // degrees across
		double Aspect = 16 / 9.0;
		double Near = 0;                     // what is nearer than this moves along with the camera, in centimetres
		float Seed = 0;                      // for the noise
		EStyle Style = EStyle::Ordinary;
		bool bHeat = false;                  // whether the fourth channel gets the heat
		bool bLive = false;                  // read out row by row, and the noise comes later (Develop.cpp)
	};
	void Put(UMaterialInstanceDynamic* On, const FShot& Shot) const;
};
