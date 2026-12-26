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

	/** How the eye is turned from where it looks by itself. */
	struct FTurn
	{
		double Tilt = 25; // degrees below level; for the other views than nose, 25 is where they look by themselves
		double Pan = 0;   // degrees to the right of the way the vehicle points
		double Zoom = 1;  // times
	};

	/** Every frame, after the vehicle has moved. It glides to a new turn. */
	void Sit(EView View, const FTurn& Turn, const AVehicle& Vehicle, const APlace* Place, double Seconds);

	/** Or on a mast, that looks there by itself. */
	void Perch(const FVector& On, const FRotator& Looks, double Zoom, double Seconds);

	FVector Eye = FVector::ZeroVector;
	FRotator Way = FRotator::ZeroRotator;
	FRotator Cabin = FRotator::ZeroRotator; // which way the cockpit points
	float Field = 70;                       // degrees from side to side
	double Near = 0;                        // what is nearer than this moves along with the eye, in centimetres
	bool bOwnShown = false;                 // whether the vehicle itself is to be seen

private:
	FTurn Now;                              // on its way to the one asked for
	EView Was = EView::Nose;
	bool bSat = false;
	FVector Behind = FVector::ZeroVector;   // where the camera that follows takes the vehicle to be
	double Yaw = 0;
	double Rope = 0;                        // how far behind it is, in centimetres
	double Raise = 0;      // degrees that it goes up when a wall is close behind a vehicle that is driven
	bool bFollowing = false;
};
