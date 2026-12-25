#pragma once

#include "CoreMinimal.h"

class APlace;
class AVehicle;

/** Where one can look from: as `view` in docs/companion.md. */
enum class EView : uint8 { Nose, Chase, Cockpit, Down };

/** Where the eye is for one of the views of a vehicle, for the live cameras and the window alike. It remembers a little, so
    that the one from behind glides. */
class FSeat
{
public:
	/** Nose, for a name that it doesn't know. */
	static EView Named(const FString& Name);

	/** Every frame, after the vehicle has moved. Tilt is in degrees below level; 25 is the middle for chase and cockpit. */
	void Sit(EView View, double Tilt, const AVehicle& Vehicle, const APlace* Place, double Seconds);

	FVector Eye = FVector::ZeroVector;
	FRotator Way = FRotator::ZeroRotator;
	FRotator Cabin = FRotator::ZeroRotator; // which way the cockpit points
	float Field = 70;                       // degrees from side to side
	double Near = 0;                        // what is nearer than this moves along with the eye, in centimetres
	bool bOwnShown = false;                 // whether the vehicle itself is to be seen

private:
	FVector Behind = FVector::ZeroVector;   // where the camera that follows takes the vehicle to be
	double Yaw = 0;
	double Rope = 0;                        // how far behind it is, in centimetres
	bool bFollowing = false;
};
